package com.teamsneakymouse.sneakydiagnostics.watch;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class CostGuardTest {
    private static int ticksUntilStopped(CostGuard guard, double before, double during, int ticks) {
        guard.begin(before);
        for (int i = 1; i <= ticks; i++) if (guard.tooCostly(during)) return i;
        guard.finished();
        return -1;
    }

    @Test void aNormalCaptureRunsToItsEnd() {
        assertEquals(-1, ticksUntilStopped(new CostGuard(), 60, 70, 600));
        assertEquals(-1, ticksUntilStopped(new CostGuard(), 5, 12, 600), "a few milliseconds more on a fast server");
    }

    @Test void aCostlyOneStopsOnceAndNotOnItsFirstTicks() {
        var guard = new CostGuard();
        int stoppedAt = ticksUntilStopped(guard, 60, 150, 600);
        assertEquals(CostGuard.SKIPPED_TICKS + CostGuard.MINIMUM_TICKS, stoppedAt);
        assertFalse(guard.tooCostly(500), "reported once");
    }

    @Test void theLongStartTickIsNotHeldAgainstIt() {
        var guard = new CostGuard();
        guard.begin(50);
        assertFalse(guard.tooCostly(20_000));
        for (int i = 0; i < 300; i++) assertFalse(guard.tooCostly(55));
    }

    @Test void onlyCostlyCapturesInARowSwitchItOff() {
        var guard = new CostGuard();
        ticksUntilStopped(guard, 50, 200, 600);
        guard.finished();
        ticksUntilStopped(guard, 50, 50, 600);
        ticksUntilStopped(guard, 50, 200, 600);
        guard.finished();
        assertFalse(guard.exhausted());
        ticksUntilStopped(guard, 50, 200, 600);
        guard.finished();
        assertTrue(guard.exhausted());
        guard.reset();
        assertFalse(guard.exhausted());
    }
}
