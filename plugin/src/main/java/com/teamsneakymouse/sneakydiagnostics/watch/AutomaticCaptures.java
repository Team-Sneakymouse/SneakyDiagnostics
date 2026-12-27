package com.teamsneakymouse.sneakydiagnostics.watch;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.teamsneakymouse.sneakydiagnostics.report.ReportCatalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The automatic captures on disk. A capture is automatic only if its folder holds {@code automatic.json} naming that
 * folder; every other capture was started by hand and is never touched here. Runs on the report writer thread.
 */
public final class AutomaticCaptures {
    public static final String FILE = "automatic.json";
    static final int KEEP_CAPTURES = 60;
    static final long KEEP_BYTES = 600L * 1024 * 1024;

    private final Path root;

    public AutomaticCaptures(Path root) { this.root = root; }

    /** Written before the first report, so the daily cap also holds after a crash during a capture. */
    public void mark(String captureId, Instant startedAt, CapturePolicy.Decision decision, Minute before) throws IOException {
        Map<String, Object> marker = new LinkedHashMap<>();
        marker.put("schemaVersion", 2);
        marker.put("captureId", captureId);
        marker.put("captureStartedAt", startedAt.toString());
        marker.put("trigger", decision.trigger());
        marker.put("why", decision.why());
        Map<String, Object> minute = new LinkedHashMap<>();
        minute.put("tps", before.tps());
        minute.put("mspt", before.mspt());
        minute.put("p95", before.p95());
        minute.put("max", before.max());
        minute.put("ticks", before.ticks());
        minute.put("over100", before.over100());
        minute.put("players", before.players());
        minute.put("heapMb", before.heapMb());
        minute.put("oldGenMb", before.oldGenMb());
        marker.put("minuteBefore", minute);
        Path directory = Files.createDirectories(root.resolve(captureId));
        Files.writeString(directory.resolve(FILE), new GsonBuilder().setPrettyPrinting().create().toJson(marker), StandardCharsets.UTF_8);
    }

    public List<CapturePolicy.Past> past() throws IOException {
        List<CapturePolicy.Past> result = new ArrayList<>();
        for (var capture : ReportCatalog.scan(root).captures()) {
            var past = read(capture);
            if (past != null) result.add(past);
        }
        return result;
    }

    /** Deletes the oldest automatic captures beyond the limits; returns how many went. */
    public int prune() throws IOException { return prune(KEEP_CAPTURES, KEEP_BYTES); }

    int prune(int keepCaptures, long keepBytes) throws IOException {
        List<ReportCatalog.Capture> delete = new ArrayList<>();
        int kept = 0;
        long bytes = 0;
        for (var capture : ReportCatalog.scan(root).captures()) {
            if (read(capture) == null) continue;
            bytes += capture.bytes();
            if (kept < keepCaptures && bytes <= keepBytes) kept++;
            else delete.add(capture);
        }
        var result = ReportCatalog.delete(root, delete);
        if (!result.failed().isEmpty()) throw new IOException("Cannot delete old automatic captures: " + result.failed());
        return result.deleted().size();
    }

    /** Null unless the marker is readable and names this very folder. */
    private static CapturePolicy.Past read(ReportCatalog.Capture capture) {
        Path marker = capture.path().resolve(FILE);
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            var json = JsonParser.parseString(Files.readString(marker, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!json.get("captureId").getAsString().equals(capture.id())) return null;
            return new CapturePolicy.Past(Instant.parse(json.get("captureStartedAt").getAsString()), json.get("trigger").getAsString());
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
