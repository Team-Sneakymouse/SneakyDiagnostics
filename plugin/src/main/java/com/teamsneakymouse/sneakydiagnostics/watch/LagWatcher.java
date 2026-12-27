package com.teamsneakymouse.sneakydiagnostics.watch;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.teamsneakymouse.sneakydiagnostics.capture.CaptureContext;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Always on: one array write per tick, one line per minute, and now and then a short coordinated capture.
 * Everything here runs on the server thread except the file work, which goes to the report writer thread.
 */
public final class LagWatcher implements Listener, AutoCloseable {
    /** The capture side of the plugin. */
    public interface Captures {
        /** False while anything is collecting, writing or resumable, or somebody else profiles with spark. */
        boolean free();
        /** True while any collector runs, whoever started it. */
        boolean collecting();
        void start(CaptureContext context);
        void stop(String reason);
        /** Called once after every collector of an automatic capture has ended. */
        void finished(String captureId);
    }

    private static final long MINUTE_NANOS = 60_000_000_000L, PAUSED_NANOS = 5 * MINUTE_NANOS;
    private static final long MINIMUM_FREE_BYTES = 2L * 1024 * 1024 * 1024;
    /** Above this share of the heap even the reports could be too much. */
    private static final double MAXIMUM_HEAP = 0.98;

    private final Logger logger;
    private final Captures captures;
    private final Executor files;
    private final WatchLog log;
    private final AutomaticCaptures saved;
    private final GcPauses gc = new GcPauses();
    private final CapturePolicy policy = new CapturePolicy(Instant.now());
    private final CostGuard guard = new CostGuard();
    private final Minute.Ticks ticks = new Minute.Ticks();
    private final List<CapturePolicy.Past> past = new ArrayList<>();
    private volatile List<CapturePolicy.Past> loaded;
    private volatile long freeBytes = Long.MAX_VALUE;
    private long windowStart = System.nanoTime(), watchNanos;
    private boolean off, captureSeen;
    private String running, lastCapture = "none since the restart";
    private Minute last;

    public LagWatcher(Logger logger, Path dataFolder, Captures captures, Executor files) {
        this.logger = logger;
        this.captures = captures;
        this.files = files;
        log = new WatchLog(dataFolder.resolve("watch"));
        saved = new AutomaticCaptures(dataFolder.resolve("reports"));
        off = log.capturesOff();
        files.execute(() -> {
            try { loaded = saved.past(); }
            catch (IOException | RuntimeException e) { logger.log(Level.WARNING, "Automatic captures stay off: cannot read the saved ones", e); }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTick(ServerTickEndEvent event) {
        long begin = System.nanoTime();
        double duration = event.getTickDuration();
        ticks.add(duration);
        if (captures.collecting()) {
            captureSeen = true;
            if (running != null && guard.tooCostly(duration)) {
                logger.warning(String.format(Locale.ROOT, "Stopping automatic capture %s: ticks went from %.1f to %.1f ms", running, guard.before(), guard.during()));
                captures.stop("automatic_cost");
            }
        } else if (running != null) {
            finish();
        }
        if (begin - windowStart >= MINUTE_NANOS) minute(begin);
        watchNanos += System.nanoTime() - begin;
    }

    private void finish() {
        guard.finished();
        captures.finished(running);
        lastCapture = String.format(Locale.ROOT, "%s (%.1f ms per tick before, %.1f during)", running, guard.before(), guard.during());
        running = null;
        if (guard.exhausted()) logger.warning("Automatic captures are off until the next restart: " + CostGuard.STRIKES + " in a row cost too much");
    }

    private void minute(long now) {
        long elapsed = now - windowStart;
        windowStart = now;
        // An empty server stops ticking; that gap says nothing about lag.
        if (elapsed > PAUSED_NANOS) { ticks.clear(); gc.take(); captureSeen = false; watchNanos = 0; policy.interrupted(); return; }
        var runtime = Runtime.getRuntime();
        var pauses = gc.take();
        var load = CaptureContext.sampleWorkload();
        long measured = System.nanoTime();
        var minute = new Minute(Instant.now(), elapsed / 1e9, ticks.count(), ticks.mean(), ticks.p95(), ticks.max(), ticks.over50(), ticks.over100(),
                (runtime.totalMemory() - runtime.freeMemory()) >> 20, runtime.maxMemory() >> 20, gc.oldGenBytes() >> 20,
                pauses.count(), pauses.millis(), pauses.maxMillis(), load.players(),
                load.worlds().stream().mapToInt(world -> world.loadedChunks()).sum(), load.worlds().stream().mapToInt(world -> world.entities()).sum(),
                captureSeen, (watchNanos + measured - now) / 1000);
        ticks.clear();
        // onTick adds this whole tick afterwards; the part before "measured" is in the line above already.
        watchNanos = now - measured;
        captureSeen = false;
        last = minute;
        files.execute(() -> {
            try {
                log.append(minute);
                freeBytes = log.freeBytes();
            } catch (IOException | RuntimeException e) { logger.log(Level.WARNING, "Cannot write the lag watch line", e); }
        });
        consider(minute);
    }

    private void consider(Minute minute) {
        if (loaded == null) return;
        if (!loaded.isEmpty()) { past.addAll(loaded); loaded = List.of(); }
        var decision = policy.observe(minute, past);
        if (decision == null || off || running != null || guard.exhausted() || !captures.free()
                || freeBytes < MINIMUM_FREE_BYTES || minute.heapMb() > minute.heapMaxMb() * MAXIMUM_HEAP) return;
        var context = CaptureContext.create(CapturePolicy.CAPTURE_SECONDS);
        var startedAt = Instant.parse(context.startedAt());
        // Counted before it starts: a capture that fails to start must not be retried every minute.
        past.removeIf(capture -> capture.startedAt().isBefore(startedAt.minusSeconds(2 * 86_400)));
        past.add(new CapturePolicy.Past(startedAt, decision.trigger()));
        files.execute(() -> {
            try {
                int deleted = saved.prune();
                if (deleted > 0) logger.info("Deleted " + deleted + " old automatic captures");
            } catch (IOException | RuntimeException e) { logger.log(Level.WARNING, "Cannot prune old automatic captures", e); }
            try { saved.mark(context.id(), startedAt, decision, minute); }
            catch (IOException | RuntimeException e) { logger.log(Level.WARNING, "Cannot mark automatic capture " + context.id(), e); }
        });
        logger.info("Automatic " + decision.trigger() + " capture " + context.id() + ": " + decision.why());
        guard.begin(minute.mspt());
        try {
            captures.start(context);
            running = context.id();
            captureSeen = true;
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "Automatic capture could not start", e);
        }
    }

    public boolean capturing() { return running != null; }

    public List<String> command(String action) {
        return switch (action) {
            case "status" -> status();
            case "on", "off" -> {
                off = action.equals("off");
                boolean store = off;
                files.execute(() -> {
                    try { log.capturesOff(store); }
                    catch (IOException e) { logger.log(Level.WARNING, "Cannot save the automatic capture switch", e); }
                });
                if (off && running != null) captures.stop("automatic_off");
                if (!off) guard.reset();
                yield List.of(off ? "Automatic captures are off, also after a restart. The one line a minute goes on." : "Automatic captures are on.");
            }
            default -> throw new IllegalArgumentException("/diagnostics auto <status|on|off>");
        };
    }

    private List<String> status() {
        var now = Instant.now();
        List<String> lines = new ArrayList<>();
        lines.add("Automatic captures: " + (off ? "off" : guard.exhausted() ? "off until the restart, they cost too much" : loaded == null ? "waiting for the saved list" : "on")
                + (running == null ? "" : ", capturing " + running));
        lines.add("Today (UTC): " + CapturePolicy.today(CapturePolicy.LAG, now, past) + " of " + CapturePolicy.LAG_PER_DAY + " lag, "
                + CapturePolicy.today(CapturePolicy.HEALTHY, now, past) + " of " + CapturePolicy.HEALTHY_PER_DAY + " comparison. Last: " + lastCapture);
        lines.add(last == null ? "No full minute yet." : String.format(Locale.ROOT,
                "Last minute: %.1f TPS, %.1f ms per tick (longest %.0f), heap %d of %d MB, %d players, %d chunks, %d entities. Watching it cost %.2f ms.",
                last.tps(), last.mspt(), last.max(), last.heapMb(), last.heapMaxMb(), last.players(), last.chunks(), last.entities(), last.watchMicros() / 1000.0));
        return lines;
    }

    @Override public void close() { gc.close(); }
}
