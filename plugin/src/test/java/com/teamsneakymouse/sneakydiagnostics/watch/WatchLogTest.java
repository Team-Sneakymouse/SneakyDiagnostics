package com.teamsneakymouse.sneakydiagnostics.watch;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WatchLogTest {
    private static final Instant NOW = Instant.parse("2026-12-26T23:59:30Z");
    @TempDir Path directory;

    private static Minute minute(Instant at) { return CapturePolicyTest.minute(at, 940, 63.5, 85, 20, true); }

    @Test void writesOneLineAMinuteWithTheHeaderOnce() throws IOException {
        var log = new WatchLog(directory);
        log.append(minute(NOW));
        new WatchLog(directory).append(minute(NOW.plusSeconds(20)));
        log.append(minute(NOW.plusSeconds(60)));
        var lines = Files.readAllLines(directory.resolve("minutes-2026-12-26.csv"));
        assertEquals(3, lines.size());
        assertEquals(Minute.HEADER, lines.getFirst());
        assertEquals(Minute.HEADER.split(",").length, lines.get(1).split(",").length);
        assertTrue(lines.get(1).startsWith("2026-12-26T23:59:30Z,60.0,940,15.67,63.50,"));
        assertTrue(Files.exists(directory.resolve("minutes-2026-12-27.csv")));
    }

    @Test void deletesOnlyItsOwnOldFiles() throws IOException {
        Path old = Files.createFile(directory.resolve("minutes-2026-01-01.csv")), other = Files.createFile(directory.resolve("notes-2026-01-01.csv"));
        Path recent = Files.createFile(directory.resolve("minutes-" + NOW.minus(Duration.ofDays(WatchLog.KEEP_DAYS)).toString().substring(0, 10) + ".csv"));
        new WatchLog(directory).append(minute(NOW));
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(other));
        assertTrue(Files.exists(recent));
    }

    @Test void theSwitchSurvivesARestart() throws IOException {
        new WatchLog(directory.resolve("watch")).capturesOff(true);
        assertTrue(new WatchLog(directory.resolve("watch")).capturesOff());
        new WatchLog(directory.resolve("watch")).capturesOff(false);
        assertFalse(new WatchLog(directory.resolve("watch")).capturesOff());
    }

    @Test void percentileAndCountsOfAMinute() {
        var ticks = new Minute.Ticks();
        for (int i = 1; i <= 100; i++) ticks.add(i + 5);
        assertEquals(100, ticks.p95());
        assertEquals(105, ticks.max());
        assertEquals(55, ticks.over50());
        assertEquals(5, ticks.over100());
        ticks.clear();
        assertEquals(0, ticks.mean());
        assertEquals(0, ticks.p95());
    }
}
