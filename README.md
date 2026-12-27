# SneakyDiagnostics

Paper 26.2+ and Velocity 3.4 diagnostics plugin for investigating server performance and connection issues. Java 25 is required. Captures are started by hand or, on Paper, by the [lag watcher](#automatic-captures). Paper collectors cover connections, entities, the tick timeline, public scheduler state, registered plugin probes, optional spark profiles, and optional Ignite scheduler and tick-phase instrumentation. Velocity supports connection captures.

## Build and install

```powershell
.\gradlew.bat build
```

Copy `plugin/build/libs/SneakyDiagnostics-<version>.jar` (not the sources JAR) to the server's `plugins/` folder and restart the server. The plugin works independently of Ignite. This project does not deploy itself or change production configuration.

The same JAR also installs in Velocity's `plugins/` folder. It contains independent Paper and Velocity entry points and shared connection-reporting code; no separate proxy companion is needed. Install it in both processes to compare their observations. Velocity does not load the Paper collectors or require Ignite. Both processes must support Java 25.

For scheduler execution and cancellation attribution, tick phases, entity-tracker send timing and packet counts, copy `ignite/build/libs/SneakyDiagnostics-Ignite-<version>.jar` to Ignite's `mods/` directory and restart. Keep only one companion version installed. Scheduler captures automatically include its measurements when available, and the `phases` and `packets` collectors need it; status reports availability. The tested baseline is Paper 26.2 build 116 with Ignite 1.2.1. Later releases are accepted when the required hook contracts remain compatible, without an exact build-number gate. See the [companion documentation](ignite/README.md) for compatibility and runtime checks.

## Repository layout

```text
api/                      Provider interface (SneakyDiagnostics-API:<version>)
plugin/                   Paper plugin, collectors, commands, and tests
ignite/                   Optional Ignite scheduler and tick-phase Mixins and hook tests
build.gradle.kts          Shared version, Java toolchain, and publishing
settings.gradle.kts       Module registration
.github/workflows/        One build/publishing workflow for all artifacts
```

Root `build`, `check`, and `clean` cover all three modules. Use `:plugin:build` or `:ignite:build` for a module-specific build. The plugin and Ignite companion use the shared root version; the API has its own stable version. The Ignite bridge uses the JVM's local MBean server and JDK values; the plugin never loads companion classes. Plugin providers use the typed API described below.

## Capture

```text
/diagnostics entities start world
/diagnostics entities status
/diagnostics entities stop
/diagnostics entities resume 120
/diagnostics timeline start 60
/diagnostics scheduler start 60
/diagnostics phases start 60
/diagnostics plugins start 60
/diagnostics plugins start 60 MagicSpells Voice
/diagnostics spark start 120
/diagnostics connections start 120
/diagnostics all start 60 world
/diagnostics all start 60 plugins=MagicSpells,Voice
/diagnostics all status
/diagnostics all stop
```

`/sneakydiagnostics` is the full command name. The individual collectors accept `start`, `status`, and `stop`; entities also accepts `resume`. Durations are wall-clock seconds, from 1 to 1800. Entity captures default to 120 seconds; other captures default to 60 seconds.

| Command | Start options | Permission |
| --- | --- | --- |
| `/diagnostics entities` | `start [world] [seconds]` or `start [seconds]` | `sneakydiagnostics.entities` |
| `/diagnostics timeline` | `start [seconds]` | `sneakydiagnostics.timeline` |
| `/diagnostics scheduler` | `start [seconds]` | `sneakydiagnostics.scheduler` |
| `/diagnostics phases` | `start [seconds]` | `sneakydiagnostics.phases` |
| `/diagnostics packets` | `start [seconds]` | `sneakydiagnostics.packets` |
| `/diagnostics plugins` | `start [seconds] [provider ...]` | `sneakydiagnostics.plugins` |
| `/diagnostics spark` | `start [seconds]` | `sneakydiagnostics.spark` |
| `/diagnostics connections` | `start [seconds] [player ...]` | `sneakydiagnostics.connections` |
| `/diagnostics all` | `start [seconds] [world] [plugins=<provider>,<provider>]` | `sneakydiagnostics.all` |

All Paper permissions default to operators. `sneakydiagnostics.all` includes the seven individual permissions. `/entitycensus <start [world] [seconds]|resume [seconds]|status|stop>` remains available with the legacy `sneaky.entitycensus` permission. Omit the world to scan all currently loaded worlds; a world filter restricts only the entity collector. Numeric single arguments to entity start are interpreted as durations; specify a duration after a numeric world name to select it explicitly.

`all start` validates every collector before starting, and shares a capture ID, timestamp, and monotonic clock across all reports. It rejects busy collectors, including pending report writes, and rolls back partial starts. Individual captures can overlap independently; starting or resuming another capture is blocked while a coordinated capture is still active. `all stop` stops all active collectors, including independently started ones. A census may finish before the requested time if it reaches the end of its traversal; timeline and scheduler collection continue for their full window.

Completion logs absolute paths under `plugins/SneakyDiagnostics/reports/<capture-id>/`. Each collector writes its own JSON file, such as `entities-1.json`, `timeline-1.json`, or `scheduler-1.json`. Stop writes partial reports. Files have the shared capture identity and offsets as well as their actual completion reason and collector-specific coverage information. Every report header carries `"schemaVersion": 2`; the layout contract is in [docs/report-schema-v2.md](docs/report-schema-v2.md).

A JSON report whose serialized size exceeds 1 MiB is written gzip-compressed as `<name>.json.gz` (for example `entities-1.json.gz`); smaller reports stay `.json`. The size is measured after serialization, so it is the same threshold for every collector. The `.sparkprofile` export and `manifest.json` are never compressed. Readers should accept both forms; `zcat`, `gzip -dc` or any gzip library reads them.

Each capture folder also holds `manifest.json`, an index of that capture only (overlapping captures have their own folders and manifests). It records the server and Java versions, the diagnostics version, every enabled plugin with its version, and workload counts at the start and end of the capture: online player count and, per world, loaded chunks and entities. Player names, UUIDs and locations are never included. `workload.atEnd` is sampled when the capture's last active collector finishes and is `null` if that never happens. Its `files` array lists every file written so far with its collector, segment, size as stored (`bytes`), `uncompressedBytes`, the SHA-256 of the file as stored, `complete`, `reason`, and `writtenAt`. Resumed census segments (`entities-2.json`) appear as additional entries. The manifest is rewritten after every file through a temporary file and an atomic move, so it is valid at any moment, including after a partial capture or an interrupted server.

Captures started by hand are never deleted automatically. List and prune them with:

```text
/diagnostics reports list
/diagnostics reports prune keep 20
/diagnostics reports prune keep 20 confirm
```

`reports list` shows each capture folder's id, age, file count and total size, newest first by capture start. The start time comes from the manifest, otherwise from a report header, otherwise from the folder's modification time, so older UUIDv4 folders and new UUIDv7 folders sort together. `reports prune keep <n>` without `confirm` only prints what it would delete. With `confirm` it deletes every capture folder except the newest `n`. A capture that is still running (including a paused, resumable census) or has a report being written is skipped and reported. Only directories directly under `reports/` whose names are capture IDs are considered; symbolic links are ignored and never followed, a folder containing an unexpected subdirectory is left untouched and reported, and I/O errors are reported per folder. Requires `sneakydiagnostics.reports` (default operator). It is not part of `sneakydiagnostics.all`, because it deletes data.

## Automatic captures

On Paper a watcher always runs. It adds each tick's duration to an array and once a minute appends one line to `plugins/SneakyDiagnostics/watch/minutes-<UTC day>.csv`: ticks per second, tick times (mean, 95th percentile, longest, over 50 and 100 ms), heap and old generation, garbage collection pauses, and the numbers of players, loaded chunks and entities. No names, UUIDs, locations or chat. The last column is what the watcher itself cost in that minute. Files are kept for 60 days (about 13 MB).

From those minutes it starts a normal coordinated capture of 30 seconds:

| Trigger | When | Pause | Per UTC day |
| --- | --- | --- | --- |
| `lag` | 3 minutes in a row below 17.5 TPS, or with 5% of ticks over 100 ms, and somebody online | 90 minutes | 4 |
| `healthy` | 10 minutes in a row at 19.5 TPS or more and at most 45 ms per tick with 5 or more players, to compare with | 4 hours | 2 |

There are also 30 minutes between any two automatic captures and none in the first 10 minutes after a start. None starts while a collector runs or writes, while a census somebody paused by hand can be resumed (an automatic capture drops its own unfinished census when it ends), while somebody runs their own spark profile, with less than 2 GB of free disk space, or with more than 98% of the heap in use. Like a manual capture, it replaces spark's background profiler. If ticks during the capture get slower than 1.5 times the minute before plus 10 ms, it stops with the reason `automatic_cost`; after two such captures in a row there are no more until the next restart.

The capture folder holds `automatic.json` with the trigger and the minute before it. That file is also what counts for the pauses and caps after a restart. Before each automatic capture the oldest automatic ones beyond 60 captures or 600 MB are deleted; a folder without a valid `automatic.json` is never deleted.

`/diagnostics auto <status|on|off>` needs `sneakydiagnostics.auto` (default operator, not part of `sneakydiagnostics.all`). `off` ends a running automatic capture and stays off after a restart; the one line a minute goes on. The numbers are constants in `CapturePolicy`, `CostGuard`, `AutomaticCaptures` and `WatchLog`.

New capture IDs use UUIDv7 with the capture start's Unix millisecond timestamp, so their folder names sort chronologically to millisecond precision. IDs created within the same millisecond have random ordering. Existing UUIDv4 capture folders retain their IDs and do not sort chronologically alongside new captures; use report timestamps when comparing both formats.

An unfinished census can be continued with `/diagnostics entities resume [seconds]` after its previous report finishes writing. Resume continues the same cursor and deduplication set, writes `entities-2.json` and subsequent segments under the same capture ID, and includes pauses in observation offsets. Entities, groups, and sections in each file describe that segment; coverage counters and unique attempts are cumulative. Combine all segments when analyzing the whole census. Starting a new census discards the paused cursor. Resume state exists only in memory and is discarded on plugin disable/restart.

The first useful capture is during the sustained 11–15 TPS condition. With the instrumented MagicSpells build installed, `/diagnostics all start 60` also collects spell measurements under the same capture ID. `/diagnostics plugins status` lists registered probes. Repeat after one controlled change when player locations and activity are comparable.

## Publishing and development

The public repository is [Team-Sneakymouse/SneakyDiagnostics](https://github.com/Team-Sneakymouse/SneakyDiagnostics).
Pushes to `main` and manual runs of the `Publish Maven` workflow build and check all modules before publishing the plugin and companion artifact sets (JAR, sources JAR, and POM) to `https://maven.sneakyrp.com/sneakymouse`. Each remote publication depends on the repository's complete checks.

Maven coordinates are `io.github.team-sneakymouse:SneakyDiagnostics:<version>` for the plugin and `io.github.team-sneakymouse:SneakyDiagnostics-Ignite:<version>` for the companion. The plugin's existing coordinates are preserved. The API, plugin and companion use the same version derived from the commit date in UTC and its 12-character hash: `yyyy.MM.dd-<hash>`. A committed Git checkout is required to build. The provider library is `io.github.team-sneakymouse:SneakyDiagnostics-API:<version>` and is bundled inside the plugin. The `Publish Maven` workflow and `publishAll` publish all three artifacts together. Existing consumers pinned to API `1.0.0` can keep using that published release; new API releases use the commit-derived version.

Each deployable plugin/companion Maven POM includes a custom `sneakyrp.deployment.type` property for deployment automation:

| Artifact | Property value | Installation directory |
| --- | --- | --- |
| `SneakyDiagnostics` | `paper-plugin,velocity-plugin` | `plugins/` on Paper servers and Velocity proxies |
| `SneakyDiagnostics-Ignite` | `ignite-mod` | Ignite's `mods/` |

The value is a comma-separated list of the platforms the JAR runs on; the plugin JAR runs on both Paper and Velocity. Read the version's `.pom` alongside its main JAR and select installation handling by this property and the target server. For example, the companion declares `<properties><sneakyrp.deployment.type>ignite-mod</sneakyrp.deployment.type></properties>`. The API library has no deployment property and must not be installed as a plugin. This is a custom deployment convention, not Maven's packaging type; both artifacts remain JARs. The property is in the POM, not repository-level `maven-metadata.xml` or Gradle's `.module` file. Existing releases lack it; deployment systems can retain their legacy behavior for missing values and should reject unknown explicit values.

CI follows SneakyDiscordLink's Infisical OIDC setup. The repository must have access to `INFISICAL_IDENTITY_ID` and `INFISICAL_DOMAIN` GitHub Actions secrets, and the identity must authorize this repository. Infisical project `lords-of-minecraft`, environment `prod`, path `/Maven` must provide `MAVEN_USERNAME` and `MAVEN_PASSWORD`.

For publishing from a local checkout, supply Gradle properties `sneakyrpUsername` and `sneakyrpPassword` outside the repository (for example in the user Gradle properties file), then run `publishAll`. The original `publishMavenPublicationToSneakyrpRepository` command remains an alias that publishes the API, plugin and companion. Never commit credentials. Root `publishToMavenLocal` can verify all three publications without remote credentials.

`SneakyDiagnosticsPlugin` owns lifecycle and command routing. The `capture` package validates coordinated starts, shares capture identity and time, and serializes detached reports off the server thread. `entity`, `timeline`, `scheduler`, `phases`, `packets`, and `integration` own their collection state. The Paper plugin uses public APIs; the optional Ignite companion instruments scheduler and tick internals. `watch` owns the lag watcher and decides when an automatic capture starts.

The original entity fields, chunk groups, and `entities-*.json` filename pattern are preserved; capture identity, coverage, and sections are additive. Files now live in capture subdirectories; resumed files contain separate segments. Update collection/analysis scripts to discover those directories and combine segments rather than assuming one file is the entire census. Remove the old `SneakyEntityCensus` JAR when installing this plugin to avoid duplicate `/entitycensus` registrations.

## Entity census fields

- Per entity: type, non-human UUID, world, position, chunk, persistence, ticking-chunk status, visibility default, age, passenger count and vehicle UUID.
- Current tracking-player count and current tracking-human count from Paper's `getTrackedBy()`. Humans are online players without `NPC` metadata. This is a heuristic, not a universal NPC detector.
- Human counts within 32, 64 and 128 blocks horizontally. These are proximity counts, not Paper's visibility algorithm or tracking candidates.
- PDC key names, namespace hints, `NPC` metadata provider names, scoreboard tags. Namespace/provider hints do not prove which plugin created an entity.
- Displays: view-range multiplier, bounding dimensions, interpolation and teleport duration, and item/block material. Display view range is not the effective server tracking range in blocks.
- Groups by world, chunk, entity type and owner hints, sorted by tracking-human subscriptions. Ten entities tracked by three humans contribute 30 subscriptions, not three unique viewers.
- Per-section counts by world, chunk, vertical section (`floor(y / 16)`) and entity type, sorted by entity density.
- Per-world snapshot availability, loaded chunks at snapshot time, visited/completed/skipped/unvisited/partial chunks, and entity attempt/sample counts. `snapshotChunks=-1` means that world has not been reached. An unavailable world cannot produce a complete census.
- Collection overhead, start/end rolling MSPT, timestamps, skipped chunks, failed reads, and completion reason.

Player names, human UUIDs, PDC values, item metadata and text-display contents are omitted. UUIDs inside arbitrary scoreboard tags are not scrubbed. Treat the report as server diagnostic data.

## Bounds and interpretation

The scanner has a wall-clock budget of 50 ms of slice time per wall second, spread over that second's remaining ticks (2.5 ms per tick at 20 TPS, about 6 ms at 8 TPS), with no slice targeting more than 10 ms; per slice it examines at most 100 entities and visits at most 4 chunks per millisecond of its target. Captures are taken by hand while the server already lags, so coverage is preferred over the extra lag; the census time is in `totalSliceNanos`. Within each world, loaded chunks nearest to a player are visited first (`visitOrder: "players-first"`), so a census that times out still covers where the players are. Census files without `budgetMillisPerSecond` used 2 ms per tick and world order. Each segment stops at its requested wall-clock duration, 100,000 unique entity attempts or 30,000 visited chunks; the traversal can then be resumed. A census ends permanently at 500,000 unique attempts across all segments. Paper calls are not preemptible, so the slice target is not a hard maximum. `maxSliceNanos` exposes overruns. The one-time snapshot copy and report dispatch at completion are outside slice timing.

Only loaded chunks with entities already loaded are read. No chunks are loaded or held with tickets. Bukkit state is accessed on the server thread; report grouping and serialization happen on a separate writer thread using detached records. Each world's loaded-chunk list is obtained when that world is reached. New chunks and entities can appear during collection; this is an incremental census, not a simultaneous snapshot. Resume keeps references to the pending chunk/entity arrays and up to 500,000 deduplication UUIDs. It rechecks chunk/world availability and entity validity; it does not revisit entities arriving in chunks already processed. Per-entity observation offsets and skip/error counters expose some of that uncertainty. UUID deduplication avoids counting an entity twice if it moves between chunks or between segments.

Label lists are capped at 64 entries and each label at 128 characters, with truncation flagged. Only automatic captures are deleted automatically; see `reports prune` for the others. On plugin disable an active partial report is queued, and the writer is allowed to finish; an abrupt process exit can still interrupt a write.

Tracking subscriptions are not measurements of tracker CPU time, update frequency, or rejected visibility checks. This plugin identifies candidate groups for a subsequent targeted NMS probe if necessary.

Paper API reference: [entity tracking](https://jd.papermc.io/paper/26.2/org/bukkit/entity/Entity.html#getTrackedBy()).

## Connection captures on Paper and Velocity

During a slowdown, run these in the respective consoles, as close together as practical:

```text
# Paper
diagnostics connections start 120
# Velocity
vdiagnostics connections start 120
```

Both accept `status` and `stop`, default to 60 seconds, and allow 1–1800 seconds. Paper's `all start` also includes connections, with the normal shared capture ID. A connections-only Paper capture includes its own tick timeline; no spark profile or entity scan is necessary. Velocity uses `/vdiagnostics` to avoid intercepting Paper's `/diagnostics`. Its console can always use the command; players require `sneakydiagnostics.connections` granted in the proxy permission system. Paper permissions do not grant proxy permissions.

When only a few players are affected, name them after the duration:

```text
diagnostics connections start 120 Alice Bob
vdiagnostics connections start 120 Alice Bob
```

Targets are numbered in the supplied order (`Alice` is target 1, `Bob` target 2 in this example), while names and UUIDs stay out of reports. Use the same ordered list in both processes if you want the target markers to refer to the same players. Exact online player names are required; unknown/offline players, duplicates, and selections over 16 players reject the entire start. The duration can be omitted (`connections start Alice Bob` uses 60 seconds). Selection applies only to that capture. A later start without names, including `all start`, has no targets.

Everyone still receives the same lightweight ping sampling. Selected players are read first within the existing per-sample limit, and their identity slots are reserved against player churn. Per-player rows contain `target`: 0 for comparison players and 1–16 for selected players. Each sample adds separate `targets` and `baseline` summaries (sampled count, unknown pings, percentiles, and high-ping thresholds); the original population summary remains available. Comparison players are not assumed to be unaffected. Missing target rows mean unobserved players, not zero latency: they may have disconnected, failed a read, or hit the overall row cap. Target selection follows the UUID in memory across reconnects during the capture. The report's target list contains only numeric markers and capture-local player numbers. Targeting adds selection, priority and comparison summaries; it does not enable deeper packet instrumentation.

Each process writes a local `reports/<capture-id>/connections-1.json` under its plugin data directory and logs the absolute path. Reports include UTC start/end times, platform/build versions, actual monotonic sample offsets, population counts, per-player ping estimates, nearest-rank p50/p95/max, and counts at or above 250/500/1000/2000 ms. Velocity rows also include the registered backend name when available. Paper includes one-second tick-duration windows. Capture IDs and anonymous player numbers are independent across processes: compare UTC times and population trends; do not join player numbers or subtract ping values to calculate backend latency. Proxy capture IDs use UUIDv4 and are not chronologically sortable.

The recorder samples public API cached ping values at most once per second. Paper calls `Player.getPing()` on the server thread; Velocity calls its public `Player.getPing()` from a scheduled task. These are application-level estimates, not fresh probes or pure network RTT. Identical successive values do not demonstrate that a keepalive reply arrived during each second. Velocity's `-1` ping remains unknown and is excluded from percentiles/threshold counts; empty populations have no percentile. Neither API reading is an isolated measurement of the proxy-to-Paper link. See the [Paper ping contract](https://jd.papermc.io/paper/26.2/org/bukkit/entity/Player.html#getPing()) and [Velocity ping contract](https://jd.papermc.io/velocity/3.4.0/com/velocitypowered/api/proxy/Player.html#getPing()).

Sample gaps expose delayed observation; missed seconds are never backfilled. Paper tick stalls delay sampling and capture completion. Proxy scheduling can also be delayed. No new sample begins at or after the requested wall-clock deadline; individual API reads cannot be preempted. No final late snapshot is fabricated. These are incremental observations, not simultaneous snapshots; proxy membership may change during a sample. Collection overhead is reported; serialization runs on a separate writer thread. Manual stops and shutdown produce partial reports. Abrupt process termination can interrupt writing. No upload, report deletion, active ping traffic, or packet interception is added.

Reads are bounded to 512 players per sample, 4,096 distinct player identities per capture, and 250,000 retained player rows. After a cap is reached, omitted player counts and `truncated` expose incomplete coverage; retained players may be a biased subset. Backend labels are capped at 128 characters. Read errors are counted without exporting exception text. Unknown ping values, read errors, truncation, early stops, or no samples mark the report incomplete. Player UUIDs are used only in memory to assign capture-local numbers; names, UUIDs, IP addresses and packet contents are omitted from reports.

These reports establish whether latency rises for one player or across the population, and whether it coincides with observed tick delays. They cannot establish packet loss, bandwidth saturation, retransmissions, event-loop queueing, a bad route, or the responsible provider. For a same-host proxy/backend setup, a follow-up investigation should correlate the capture times with host network/TCP counters and measurements from affected clients. Healthy tick durations alone do not prove that proxy processing or networking is healthy.

## Tick timeline

Paper tick-end events are grouped into one-second windows using the shared capture clock. Each window reports observed tick count, mean/min/max duration, counts over 50/100 ms, first/last server tick numbers, and first/last `Bukkit.getCurrentTick()` values (the counter other records carry; see the schema's tick identity section). Empty seconds remain gaps rather than invented zero-cost ticks. Offsets describe tick-end observations; Paper's duration excludes remaining tick-end listeners and idle sleep. These are server-wide measurements, not per-plugin CPU timings. Handler collection overhead is recorded separately; report dispatch is outside that timing.

The timeline also counts entity spawns while it records (`spawns`): per one-second window, by spawn reason and entity type, with cancelled spawns counted apart. For `CUSTOM` and `DEFAULT` spawns it names the spawning plugin, the first plugin class on the spawning stack (one stack walk per such spawn, only while recording; a hint, not proof). Natural spawning is disabled on Lords of Minecraft, so `analyze_capture.py` flags any natural-type reason (`NATURAL`, `CHUNK_GEN`, spawners, raids and the like) loudly. At most 512 reason x type x plugin keys; see the schema for the fields.

## spark profiles

`/diagnostics all start [seconds]` attempts a spark execution profile for the same capture window. `/diagnostics spark start [seconds]` captures only spark. Both default to 60 seconds. Reports contain `spark-1.json` and, on successful export, `profile.sparkprofile` in the shared capture folder. Open the binary file by dragging it into [spark's viewer](https://spark.lucko.me/). Nothing is uploaded automatically.

Diagnostics cancels any running spark profiler and starts a dedicated server-thread execution sampler at a 4 ms interval with no slow-tick threshold. Like the other collectors, its deadline is checked at tick end; a stalled tick can extend collection. Stop, rollback, and plugin disable finalize owned sessions; finalization and export run on the report writer thread. Waiting for that writer can also extend sampling; `exportAfterMillis` and `snapshotAfterMillis` expose the actual export/finalization offsets. Pending exports block a new spark capture. Administrators can still stop or replace the owned sampler through spark; diagnostics detects a changed session and marks its report partial.

Existing profilers are cancelled without exporting or restoring them, including background, allocation, lock, slow-tick-only, and server-thread-excluding profiles. Each diagnostics capture uses a fresh execution sampler rather than retained history. Missing, disabled, or incompatible spark produces a skip report while the other collectors continue.

Exports are labelled `coverage: dedicated_session`, with `owned: true`. `complete` describes normal diagnostics completion and successful export; tick-end checks and asynchronous finalization can extend the actual sampling window. Consult the profile's own sampling windows and the recorded export offsets for exact coverage. World filters apply only to the entity collector.

spark's public API exposes metrics but no profiling lifecycle/export interface. The optional adapter discovers the public Bukkit service where available, otherwise the standalone plugin or Paper's bundled module, and calls spark implementation methods directly without command dispatch. Reflection is isolated to this adapter; no spark classes or dependencies are bundled into diagnostics. Compatibility is checked by method contracts before cancelling a running profiler; failures are reported as skips.

The export/ownership proof can run against a local bundled spark JAR without starting Minecraft:

```powershell
.\gradlew.bat :plugin:verifySpark -PsparkJar="C:/path/to/spark-paper.jar"
```

## Scheduler snapshots

At most once per wall-clock second at tick end, capture pending sync/async tasks by owning plugin and scheduler task implementation class, cancelled flags, and active async worker counts by plugin. Task implementation classes are scheduler wrappers: the runnable class is unavailable through the public interface. Worker thread names and task IDs are not written.

New/missing task IDs between complete snapshots describe observed churn. They are not exact creation, execution, or cancellation rates, and short-lived tasks between snapshots are missed. Async state can also change during a read. Diagnostics' own pending census task is included. Grouping is capped at 50,000 examined tasks, 5,000 workers, and 512 groups per snapshot; truncation and overflow counts are explicit, and truncated task-ID sets cannot produce churn comparisons. The Bukkit calls copy their full lists before these caps apply, so snapshot overhead includes potentially expensive non-preemptible list copies.

## Plugin measurements

Plugins measure themselves through the shared probe in the SneakyDiagnostics API: `Diagnostics.probe(plugin, version, instrumentation)` returns a handle with `start`/`end`, `count` and `level`, which the service records and reports like any other provider (one `plugins-<provider>-1.json` per plugin, `sneakydiagnostics.probe/1`, with self time, percentiles, the slowest calls and per-second series). Nothing is timed or allocated unless a capture runs, and a plugin keeps working, unmeasured, when SneakyDiagnostics is absent or reloaded alone. [docs/plugin-providers.md](docs/plugin-providers.md) has the quick start, the rules, the migration steps for plugins that carry a copied `Probe`, and the verification checklist.

The instrumented MagicSpells build (based on `b462388fcc10`, published baseline `2026.10.16-b462388fcc10`) registers a provider through the typed SneakyDiagnostics API. `/diagnostics plugins start 60` collects its existing spell, subspell, passive, event, scheduled-task, reagent and inventory-scan timings. `/diagnostics all start 60` includes the same measurements with the entities, timeline and scheduler captures.

By default every registered provider participates. `plugins start [seconds] [provider ...]` and the `plugins=<provider>,<provider>` option of `all start` select providers instead; only those are started and the others are absent from the report. Names are matched case-insensitively against registered plugin names (Tab completes them), at most 32 per start. An unknown or duplicate name rejects the whole start before anything runs. The duration may be omitted when the first option is not an integer, for example `/diagnostics plugins start MagicSpells`. `/diagnostics plugins status` lists registered providers and, during a capture, the selection.

The shared capture folder gets `plugins-1.json`, an index with the selection, one entry per provider (build and instrumentation version, start status, completion reason, per-provider `complete`, error, and the `file` holding its data), `incompleteProviders`, and the collector `complete` flag. Each provider's measurements are in its own file, `plugins-<provider>-1.json`, where `<provider>` is the lowercased plugin name with characters outside `[a-z0-9._-]` replaced by `_` (later names that collapse to the same slug get `~2`, `~3`); read the index `file` field rather than deriving names. A provider that only partly covered the capture is listed in `incompleteProviders` and does not make the collector incomplete; the collector is incomplete when the capture did not end as `completed` or a provider failed to start or stop. See [report schema v2](docs/report-schema-v2.md). MagicSpells includes calls, inclusive/self/max nanoseconds, inventory slots and item-match counts. Timings are server-thread wall time; async execution is excluded. Inclusive rows overlap one another and scheduler probes. Instrumentation `magicspells-execution-2` preserves independent global, operation and loaded-spell aggregates when detail overflows. Detail capacity is calculated from the provider report allowance after reserving aggregate space; `limits.maxDetailKeys` reports the effective budget. Rank spells by `spellTotals.selfNanos` and inspect `totalsComplete`, `spellTotalsComplete`, `operationTotalsComplete` and `detailComplete` separately. Oversized spell exports retain combined omitted totals instead of losing the entire provider report.

Instrumentation `magicspells-execution-3` adds canonical `spellKey` with configured spelling and a bounded `taskLifecycle` section. Boundary inventories include tasks registered before capture, group pending work by spell/source/kind/delay/interval, and report age/creation ranges. The largest 512 groups are ranked before export truncation. Counters distinguish helper registrations, repeating executions, one-shot completion and cancellation requests/removals. Check `inventoryComplete`, `lifecycleComplete`, unknown metadata/owners, overflow and actual observation offsets independently of timing coverage. Next-run ticks are explicitly unavailable through the public scheduler. Direct Bukkit work has unknown historical metadata; external removals are reconciled without inferring cancellation or execution counts. `allPluginLifecycleComplete` is false: direct tasks can appear and disappear between observations. An end snapshot after the event deadline explicitly leaves an uncovered interval. Registry metadata is capped at 65,536 entries, removed on supported termination and cleared on reload/disable; external cancellation metadata is reconciled at capture boundaries. See [provider details](docs/plugin-providers.md#magicspells-scheduler-capture).

Install both rebuilt plugin JARs for this integration. The baseline MagicSpells release does not expose the new provider. The instrumented build removes `/ms perf` and its standalone reports; capture control and report writing belong to SneakyDiagnostics. MagicSpells still runs without SneakyDiagnostics, with measurements disabled. No API JAR needs to be installed separately. Close/reload during capture preserves the provider's partial results and marks it incomplete.

See [the provider guide](docs/plugin-providers.md) for the reusable interface, build dependency, lifecycle contract and classloader verification.

The instrumented SneakyVoiceChat build registers a `voice-routing-1` provider with the same commands. Its four fixed groups cover normal, whisper, shout and broadcast. Measurements include microphone-event volume, handler/dispatch/query wall time, submission-to-start delay, effective ranges, player-query candidates/matches, recipient/send counts and unstarted/in-flight work at the capture boundary. Collection is thread-safe, bounded and omits player identities and audio payloads. Dispatches scheduled before capture are counted without fabricating queue delay. Timings overlap and send calls returning normally do not prove network delivery. See the voice checkout's README for detailed field meanings and a live smoke checklist.

## Deeper probes

With the companion installed, `/diagnostics packets start [seconds]` (also part of `all`, permission `sneakydiagnostics.packets`) writes `packets-1.json`. Its `tracker` section is the server-thread time the entity tracker spends sending each tracked entity's changes (`ServerEntity.sendChanges`, with its metadata part split out), grouped by entity type and owner hint; player checks are not included. The packets probe adds outbound packets by class (sends on the server thread and other threads, server-thread time inside `Connection.send`, which includes ProtocolLib and the Netty hand-off), outbound packets by send cause (tracker update, metadata, spawn and despawn, entity events, broadcasts, particles, chunks, other) with fan-out, tracker packets by entity type and owner (the plugin that spawned the entity when it was spawned during a capture, else the owner hint), and inbound packets handled on the server thread by class, all with per-second series. No player identities, payloads or bytes on the wire are recorded. Without the companion the report says the measurements are unavailable. See [report schema v2](docs/report-schema-v2.md#packets-1json-tracker-sends) and the [companion documentation](ignite/README.md#packets).

With the companion installed, `/diagnostics scheduler start` and `/diagnostics all start` also capture task creation, sync/async runnable and consumer execution, callable execution, individual/plugin cancellation requests, repeated individual cancellation requests, and deferred cancellation scans. The scheduler report's `ignite` section groups these by owner, body class, sync flag, event, and cancellation caller. It includes started/completed/throwing counts, total/max duration, observation offsets, overflow counters, and unfinished scopes at stop. It also keeps the longest individual scheduler and event-listener calls of at least 1 ms with capture offsets and, on the server thread, the server tick, so slow ticks can be matched to them (see the [companion documentation](ignite/README.md#slow-calls-when-not-only-how-much)). Without the companion, public snapshots remain available.

`/diagnostics phases start` (also part of `/diagnostics all start`) writes `phases-1.json`: for every server tick, the server-thread time of each tick phase in microseconds — tick-start tasks (inbound packets and queued tasks), the Bukkit scheduler, each world's entities, chunks, entity tracker, block entities, block events, natural spawning (mob-cap bookkeeping, per-chunk spawning and custom spawners separately, with call counters) and the rest of the world tick, connections, SneakyDiagnostics' own work, and the rest of the tick. Phases are exclusive (nested phases are subtracted), so with Paper's measured tick duration they add up exactly. It needs the companion; without it the report says the phases are unavailable. Details are in the [companion documentation](ignite/README.md#tick-phases) and the [schema](docs/report-schema-v2.md#tick-phases-phases-1json).

Probe state is bounded to 2,048 groups and 100,000 entries in each task-identity/cancellation map, with labels capped at 192 characters. Hooks bypass aggregation outside captures; captures expire on their monotonic deadline even when no tick arrives. Execution durations are inclusive wall time, not CPU time. Cancellation requests do not count removed tasks, and request/deferred/execution scopes can overlap. Creation timing measures probe bookkeeping. Unknown targets can predate capture; a caller frame is evidence of a call site, not proven plugin ownership. Read report notes before comparing totals.

The instrumented MagicSpells integration supplies its existing spell/event/task measurements. Dedicated MagicSpells spatial-query caller/radius/candidate counts, altered-block history lifecycle and separate undo/particle timings remain future work. [Ignite](https://github.com/vectrix-space/ignite) supplies class transformation; compatibility contracts and a runtime proof belong in the [companion module](ignite/README.md).

## Verification

`build` runs tests for capture preflight/rollback and shared identity, option validation, tick-window alignment, scheduler ownership/churn/overflow, entity extraction/section density, and paused census traversal across resumed segments and chunk/world unloads. The scanner tests reject unexpected world/chunk calls, including chunk loading. Companion tests cover hook contracts, bounded aggregation, cancellation attribution, capture expiration, and detached reports; bridge tests exercise JDK-only communication and protocol mismatch.

The opt-in `:ignite:verifyRuntime` check uses real Ignite transformations against Paper scheduler classes, preserving return values/exceptions and verifying a separate plugin classloader. It starts no Minecraft server. Its warm-loop timing is a synthetic smoke measurement, not a server TPS benchmark. Verify commands, permissions, reports, and probe overhead on an isolated Paper server before production deployment.

## Analysis tools

The `tools/` directory holds Python scripts for reading captures: `analyze_capture.py` (inventory, tick timeline, per-provider, scheduler and listener rankings, entity census, spawn counts, and correlation of slow timeline windows with provider series and scheduler snapshots), `analyze_spark.py` (spark window ownership/coverage and per-package attribution of server-thread time) and `diff_captures.py` (before/after comparison for the controlled-change workflow, with loud workload and completeness warnings). They read both the v1 and v2 report layouts and are run with `uv run python -I tools/<script>.py`; see [tools/README.md](tools/README.md).
