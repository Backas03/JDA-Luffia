package kr.kro.backas.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveClockTest {

    private static final LiveClock START = new LiveClock(10_000, 0, 0, 1.0, false);

    @Test
    void steadyPlaybackNeedsNoCorrection() {
        assertTrue(new LiveClock(10_200, 0, 0, 1.0, false).continues(START, 200));
        assertTrue(new LiveClock(10_200 + LiveClock.TOLERANCE_MS, 0, 0, 1.0, false).continues(START, 200));
    }

    @Test
    void seekingIsACorrection() {
        assertFalse(new LiveClock(10_201 + LiveClock.TOLERANCE_MS, 0, 0, 1.0, false).continues(START, 200));
        assertFalse(new LiveClock(5_000, 0, 0, 1.0, false).continues(START, 200));
    }

    @Test
    void speedScalesTheExpectedPosition() {
        LiveClock doubled = new LiveClock(10_000, 0, 0, 2.0, false);
        assertTrue(new LiveClock(12_000, 0, 0, 2.0, false).continues(doubled, 1_000));
        assertFalse(new LiveClock(11_000, 0, 0, 2.0, false).continues(doubled, 1_000));
    }

    @Test
    void pausedClockStandsStill() {
        LiveClock paused = new LiveClock(10_000, 0, 0, 1.0, true);
        assertTrue(new LiveClock(10_000, 0, 0, 1.0, true).continues(paused, 60_000));
        assertFalse(new LiveClock(10_000, 0, 0, 1.0, false).continues(paused, 200));
    }

    @Test
    void changingSyncOrSpeedIsACorrection() {
        assertFalse(new LiveClock(10_200, 500, 0, 1.0, false).continues(START, 200));
        assertFalse(new LiveClock(10_200, 0, 500, 1.0, false).continues(START, 200));
        assertFalse(new LiveClock(10_200, 0, 0, 1.25, false).continues(START, 200));
    }
}
