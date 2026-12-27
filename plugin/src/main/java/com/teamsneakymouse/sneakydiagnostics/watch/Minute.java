package com.teamsneakymouse.sneakydiagnostics.watch;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Locale;

/** What the watcher keeps of one minute. Counts and timings only: no player names, UUIDs, locations or chat. */
public record Minute(Instant at, double seconds, int ticks, double mspt, double p95, double max, int over50, int over100,
                     long heapMb, long heapMaxMb, long oldGenMb, int gcCount, long gcMillis, long gcMaxMillis,
                     int players, int chunks, int entities, boolean capturing, long watchMicros) {
    public static final String HEADER = "time,seconds,ticks,tps,mspt,p95,max,over50,over100,heapMb,heapMaxMb,oldGenMb,"
            + "gcCount,gcMs,gcMaxMs,players,chunks,entities,capturing,watchMicros";

    public double tps() { return seconds <= 0 ? 0 : Math.min(20, ticks / seconds); }

    public String csv() {
        return String.format(Locale.ROOT, "%s,%.1f,%d,%.2f,%.2f,%.1f,%.1f,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d",
                at.truncatedTo(ChronoUnit.SECONDS), seconds, ticks, tps(), mspt, p95, max, over50, over100, heapMb, heapMaxMb, oldGenMb,
                gcCount, gcMillis, gcMaxMillis, players, chunks, entities, capturing ? 1 : 0, watchMicros);
    }

    /** Tick durations of the current minute in a fixed array; server thread only. */
    static final class Ticks {
        private final double[] millis = new double[2400];
        private int count, over50, over100;
        private double sum, max;

        void add(double duration) {
            if (count < millis.length) millis[count] = duration;
            count++;
            sum += duration;
            max = Math.max(max, duration);
            if (duration > 50) over50++;
            if (duration > 100) over100++;
        }
        void clear() { count = over50 = over100 = 0; sum = max = 0; }
        int count() { return count; }
        int over50() { return over50; }
        int over100() { return over100; }
        double max() { return max; }
        double mean() { return count == 0 ? 0 : sum / count; }
        /** Nearest rank; sorts in place, so call it once, right before {@link #clear()}. */
        double p95() {
            int kept = Math.min(count, millis.length);
            if (kept == 0) return 0;
            Arrays.sort(millis, 0, kept);
            return millis[(int) Math.ceil(kept * 0.95) - 1];
        }
    }
}
