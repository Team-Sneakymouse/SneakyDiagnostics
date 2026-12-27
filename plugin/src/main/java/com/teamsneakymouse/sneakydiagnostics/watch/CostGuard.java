package com.teamsneakymouse.sneakydiagnostics.watch;

/** Compares tick times during an automatic capture with the minute before it. Server thread only. */
public final class CostGuard {
    static final double FACTOR = 1.5, EXTRA_MILLIS = 10;
    /** The start itself takes one long tick, and a few ticks prove nothing. */
    static final int SKIPPED_TICKS = 2, MINIMUM_TICKS = 100;
    static final int STRIKES = 2;

    private double before, sum;
    private int seen, counted, strikes;
    private boolean stopped;

    void begin(double msptBefore) {
        before = msptBefore;
        sum = 0;
        seen = counted = 0;
        stopped = false;
    }

    /** True once, when the running capture should be stopped. */
    boolean tooCostly(double tickMillis) {
        if (stopped || ++seen <= SKIPPED_TICKS) return false;
        sum += tickMillis;
        counted++;
        if (counted < MINIMUM_TICKS || during() <= before * FACTOR + EXTRA_MILLIS) return false;
        stopped = true;
        strikes++;
        return true;
    }

    /** Called when a capture ran to its end: only costly captures in a row count. */
    void finished() { if (!stopped) strikes = 0; }
    boolean exhausted() { return strikes >= STRIKES; }
    void reset() { strikes = 0; }
    double before() { return before; }
    double during() { return counted == 0 ? 0 : sum / counted; }
}
