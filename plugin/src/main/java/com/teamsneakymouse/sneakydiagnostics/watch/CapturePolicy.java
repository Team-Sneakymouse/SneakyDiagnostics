package com.teamsneakymouse.sneakydiagnostics.watch;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;

/** Decides, minute by minute, when a capture is worth its cost. No clock, server or files of its own. */
public final class CapturePolicy {
    public static final String LAG = "lag", HEALTHY = "healthy";

    public static final int CAPTURE_SECONDS = 30;
    static final double LAG_TPS = 17.5, LAG_LONG_TICKS = 0.05;
    static final double HEALTHY_TPS = 19.5, HEALTHY_MSPT = 45, HEALTHY_LONG_TICKS = 0.01;
    static final int LAG_MINUTES = 3, HEALTHY_MINUTES = 10, HEALTHY_PLAYERS = 5;
    static final int LAG_PER_DAY = 4, HEALTHY_PER_DAY = 2;
    static final Duration WARM_UP = Duration.ofMinutes(10), AFTER_ANY = Duration.ofMinutes(30),
            AFTER_LAG = Duration.ofMinutes(90), AFTER_HEALTHY = Duration.ofHours(4);

    /** An automatic capture that was started earlier, also before a restart. */
    public record Past(Instant startedAt, String trigger) {}
    public record Decision(String trigger, String why) {}

    private final Instant watchingSince;
    private int lagging, healthy;

    public CapturePolicy(Instant watchingSince) { this.watchingSince = watchingSince; }

    public static boolean isLagging(Minute minute) {
        return minute.players() > 0 && minute.ticks() > 0
                && (minute.tps() < LAG_TPS || minute.over100() >= minute.ticks() * LAG_LONG_TICKS);
    }

    public static boolean isHealthy(Minute minute) {
        return minute.players() >= HEALTHY_PLAYERS && minute.tps() >= HEALTHY_TPS && minute.mspt() <= HEALTHY_MSPT
                && minute.over100() <= minute.ticks() * HEALTHY_LONG_TICKS;
    }

    /** Counts the minute and returns the capture that is due, or null. A due capture stays due until it is in {@code past}. */
    public Decision observe(Minute minute, List<Past> past) {
        // Measuring changes the tick times, so a minute with a capture in it proves neither state.
        if (minute.capturing() || minute.at().isBefore(watchingSince.plus(WARM_UP))) { interrupted(); return null; }
        lagging = isLagging(minute) ? lagging + 1 : 0;
        healthy = isHealthy(minute) ? healthy + 1 : 0;
        if (lagging >= LAG_MINUTES && allowed(LAG, minute.at(), past)) {
            return new Decision(LAG, String.format(Locale.ROOT, "%d lagging minutes, last %.1f TPS at %.1f ms per tick with %d players",
                    lagging, minute.tps(), minute.mspt(), minute.players()));
        }
        if (healthy >= HEALTHY_MINUTES && allowed(HEALTHY, minute.at(), past)) {
            return new Decision(HEALTHY, String.format(Locale.ROOT, "comparison: %d smooth minutes, last %.1f ms per tick with %d players",
                    healthy, minute.mspt(), minute.players()));
        }
        return null;
    }

    /** Minutes only count in a row, so a gap in the measurements starts both counts again. */
    public void interrupted() { lagging = healthy = 0; }

    static boolean allowed(String trigger, Instant now, List<Past> past) {
        boolean lag = trigger.equals(LAG);
        var today = now.atOffset(ZoneOffset.UTC).toLocalDate();
        int count = 0;
        for (Past capture : past) {
            if (now.isBefore(capture.startedAt().plus(AFTER_ANY))) return false;
            if (!capture.trigger().equals(trigger)) continue;
            if (now.isBefore(capture.startedAt().plus(lag ? AFTER_LAG : AFTER_HEALTHY))) return false;
            if (capture.startedAt().atOffset(ZoneOffset.UTC).toLocalDate().equals(today)) count++;
        }
        return count < (lag ? LAG_PER_DAY : HEALTHY_PER_DAY);
    }

    static long today(String trigger, Instant now, List<Past> past) {
        var today = now.atOffset(ZoneOffset.UTC).toLocalDate();
        return past.stream().filter(p -> p.trigger().equals(trigger) && p.startedAt().atOffset(ZoneOffset.UTC).toLocalDate().equals(today)).count();
    }
}
