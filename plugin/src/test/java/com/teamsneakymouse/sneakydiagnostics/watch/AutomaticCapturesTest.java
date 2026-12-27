package com.teamsneakymouse.sneakydiagnostics.watch;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AutomaticCapturesTest {
    private static final Instant BASE = Instant.parse("2026-12-20T00:00:00Z");
    @TempDir Path root;

    private static String id(int n) { return new UUID(0x0123456789abL << 16 | 0x7000, n | Long.MIN_VALUE).toString(); }

    private String manual(int n, int bytes) throws IOException {
        Path folder = Files.createDirectories(root.resolve(id(n)));
        Files.writeString(folder.resolve("manifest.json"), "{\"schemaVersion\":2,\"captureId\":\"" + id(n) + "\",\"captureStartedAt\":\"" + at(n) + "\",\"files\":[]}");
        Files.write(folder.resolve("timeline-1.json"), new byte[bytes]);
        return id(n);
    }
    private String automatic(int n, int bytes, String trigger) throws IOException {
        manual(n, bytes);
        new AutomaticCaptures(root).mark(id(n), at(n), new CapturePolicy.Decision(trigger, "test"), CapturePolicyTest.minute(at(n), 940, 63, 85, 20, false));
        return id(n);
    }
    private static Instant at(int n) { return BASE.plus(Duration.ofHours(n)); }
    private boolean exists(String id) { return Files.exists(root.resolve(id)); }

    @Test void remembersItsOwnCapturesAndTheirTriggers() throws IOException {
        manual(1, 10);
        automatic(2, 10, CapturePolicy.LAG);
        automatic(3, 10, CapturePolicy.HEALTHY);
        assertEquals(List.of(new CapturePolicy.Past(at(3), CapturePolicy.HEALTHY), new CapturePolicy.Past(at(2), CapturePolicy.LAG)), new AutomaticCaptures(root).past());
        var marker = JsonParser.parseString(Files.readString(root.resolve(id(2)).resolve(AutomaticCaptures.FILE))).getAsJsonObject();
        assertEquals(63, marker.getAsJsonObject("minuteBefore").get("mspt").getAsDouble());
    }

    @Test void aMarkedCaptureCountsEvenIfTheServerDiedBeforeItsFirstReport() throws IOException {
        new AutomaticCaptures(root).mark(id(4), at(4), new CapturePolicy.Decision(CapturePolicy.LAG, "test"), CapturePolicyTest.minute(at(4), 940, 63, 85, 20, false));
        assertEquals(1, new AutomaticCaptures(root).past().size());
    }

    @Test void pruningDeletesTheOldestAutomaticOnesAndNeverAManualOne() throws IOException {
        String oldManual = manual(1, 10_000);
        String oldest = automatic(2, 10, CapturePolicy.LAG), kept = automatic(3, 10, CapturePolicy.LAG), newest = automatic(5, 10, CapturePolicy.HEALTHY);
        String newManual = manual(4, 10_000);
        assertEquals(1, new AutomaticCaptures(root).prune(2, Long.MAX_VALUE));
        assertFalse(exists(oldest));
        for (String id : List.of(oldManual, kept, newest, newManual)) assertTrue(exists(id), id);
    }

    @Test void pruningAlsoKeepsWithinTheDiskBudgetOfAutomaticCaptures() throws IOException {
        manual(9, 50_000);
        String old = automatic(1, 4000, CapturePolicy.LAG), kept = automatic(2, 4000, CapturePolicy.LAG);
        assertEquals(1, new AutomaticCaptures(root).prune(10, 6000));
        assertFalse(exists(old));
        assertTrue(exists(kept));
        assertTrue(exists(id(9)));
    }

    @Test void aBrokenOrCopiedMarkerDoesNotMakeACaptureDeletable() throws IOException {
        String broken = manual(1, 10), copied = manual(2, 10);
        Files.writeString(root.resolve(broken).resolve(AutomaticCaptures.FILE), "{ nope");
        Files.copy(root.resolve(automatic(3, 10, CapturePolicy.LAG)).resolve(AutomaticCaptures.FILE), root.resolve(copied).resolve(AutomaticCaptures.FILE));
        assertEquals(1, new AutomaticCaptures(root).prune(0, 0));
        assertTrue(exists(broken));
        assertTrue(exists(copied));
    }

    @Test void noReportsFolderIsNoCaptures() throws IOException {
        var captures = new AutomaticCaptures(root.resolve("missing"));
        assertTrue(captures.past().isEmpty());
        assertEquals(0, captures.prune());
    }
}
