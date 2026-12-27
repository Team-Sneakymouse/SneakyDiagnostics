package com.teamsneakymouse.sneakydiagnostics.watch;

import static org.junit.jupiter.api.Assertions.*;

import com.teamsneakymouse.sneakydiagnostics.watch.CapturePolicy.Past;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CapturePolicyTest {
    private static final Instant START = Instant.parse("2026-12-26T08:00:00Z");
    private static final Instant WARM = START.plus(CapturePolicy.WARM_UP);

    static Minute minute(Instant at, int ticks, double mspt, int over100, int players, boolean capturing) {
        return new Minute(at, 60, ticks, mspt, mspt * 1.5, mspt * 3, over100, over100, 9000, 12288, 8000, 0, 0, 0, players, 7000, 29000, capturing, 100);
    }
    private static Minute lag(Instant at) { return minute(at, 940, 63, 85, 20, false); }
    private static Minute smooth(Instant at) { return minute(at, 1200, 30, 0, 20, false); }

    /** Feeds one minute at a time, records captures like the watcher does, and returns them. */
    private static List<Past> run(CapturePolicy policy, Instant from, int minutes, java.util.function.Function<Instant, Minute> kind, List<Past> past) {
        var started = new ArrayList<Past>();
        for (int i = 0; i < minutes; i++) {
            Instant at = from.plus(Duration.ofMinutes(i));
            var decision = policy.observe(kind.apply(at), past);
            if (decision == null) continue;
            var capture = new Past(at, decision.trigger());
            past.add(capture);
            started.add(capture);
        }
        return started;
    }

    @Test void onlySustainedLagTriggers() {
        var policy = new CapturePolicy(START);
        for (int i = 0; i < 20; i++) {
            Instant at = WARM.plus(Duration.ofMinutes(i));
            assertNull(policy.observe(i % CapturePolicy.LAG_MINUTES == 0 ? smooth(at) : lag(at), List.of()));
        }
        var other = new CapturePolicy(START);
        var started = run(other, WARM, CapturePolicy.LAG_MINUTES, CapturePolicyTest::lag, new ArrayList<>());
        assertEquals(1, started.size());
        assertEquals(CapturePolicy.LAG, started.getFirst().trigger());
    }

    @Test void longTicksAreLagEvenAtFullSpeedButAnEmptyServerNeverIs() {
        assertTrue(CapturePolicy.isLagging(minute(WARM, 1190, 40, 80, 10, false)));
        assertFalse(CapturePolicy.isLagging(minute(WARM, 1190, 40, 5, 10, false)));
        assertFalse(CapturePolicy.isLagging(minute(WARM, 300, 80, 200, 0, false)));
        assertFalse(CapturePolicy.isLagging(minute(WARM, 0, 0, 0, 3, false)));
    }

    @Test void startUpLagDoesNotCount() {
        var policy = new CapturePolicy(START);
        int warmUp = (int) CapturePolicy.WARM_UP.toMinutes();
        var started = run(policy, START, warmUp + CapturePolicy.LAG_MINUTES, CapturePolicyTest::lag, new ArrayList<>());
        assertEquals(1, started.size());
        assertFalse(started.getFirst().startedAt().isBefore(WARM.plus(Duration.ofMinutes(CapturePolicy.LAG_MINUTES - 1))));
    }

    @Test void minutesWithACaptureInThemProveNothing() {
        var policy = new CapturePolicy(START);
        assertTrue(run(policy, WARM, 30, at -> minute(at, 700, 85, 200, 20, true), new ArrayList<>()).isEmpty());
    }

    @Test void aGapStartsTheCountAgain() {
        for (boolean capture : new boolean[]{true, false}) {
            var policy = new CapturePolicy(START);
            for (int i = 0; i < CapturePolicy.LAG_MINUTES - 1; i++) assertNull(policy.observe(lag(WARM.plus(Duration.ofMinutes(i))), List.of()));
            Instant gap = WARM.plus(Duration.ofMinutes(CapturePolicy.LAG_MINUTES));
            if (capture) assertNull(policy.observe(minute(gap, 940, 63, 85, 20, true), List.of()));
            else policy.interrupted();
            for (int i = 1; i < CapturePolicy.LAG_MINUTES; i++) assertNull(policy.observe(lag(gap.plus(Duration.ofMinutes(i))), List.of()));
            assertNotNull(policy.observe(lag(gap.plus(Duration.ofMinutes(CapturePolicy.LAG_MINUTES))), List.of()));
        }
    }

    @Test void aWholeDayOfLagKeepsThePauseAndTheCap() {
        var policy = new CapturePolicy(START);
        var started = run(policy, WARM, 15 * 60, CapturePolicyTest::lag, new ArrayList<>());
        assertEquals(CapturePolicy.LAG_PER_DAY, started.size());
        for (int i = 1; i < started.size(); i++) {
            assertFalse(started.get(i).startedAt().isBefore(started.get(i - 1).startedAt().plus(CapturePolicy.AFTER_LAG)));
        }
    }

    @Test void theCapIsPerDayAndCountsCapturesFromBeforeARestart() {
        var past = new ArrayList<Past>();
        for (int i = 0; i < CapturePolicy.LAG_PER_DAY; i++) past.add(new Past(START.minus(Duration.ofHours(7 - i)), CapturePolicy.LAG));
        assertTrue(run(new CapturePolicy(START), WARM, 12 * 60, CapturePolicyTest::lag, past).isEmpty());
        Instant tomorrow = Instant.parse("2026-12-27T00:00:00Z");
        assertEquals(1, run(new CapturePolicy(START), tomorrow, 10, CapturePolicyTest::lag, past).size());
    }

    @Test void smoothServersGetAFewComparisonCaptures() {
        var started = run(new CapturePolicy(START), WARM, 15 * 60, CapturePolicyTest::smooth, new ArrayList<>());
        assertEquals(CapturePolicy.HEALTHY_PER_DAY, started.size());
        assertTrue(started.stream().allMatch(p -> p.trigger().equals(CapturePolicy.HEALTHY)));
        assertTrue(run(new CapturePolicy(START), WARM, 15 * 60, at -> minute(at, 1200, 20, 0, CapturePolicy.HEALTHY_PLAYERS - 1, false), new ArrayList<>()).isEmpty());
    }

    @Test void theTwoKindsKeepTheirDistance() {
        var past = new ArrayList<>(List.of(new Past(WARM, CapturePolicy.HEALTHY)));
        assertFalse(CapturePolicy.allowed(CapturePolicy.LAG, WARM.plus(CapturePolicy.AFTER_ANY).minusSeconds(1), past));
        assertTrue(CapturePolicy.allowed(CapturePolicy.LAG, WARM.plus(CapturePolicy.AFTER_ANY), past));
    }
}
