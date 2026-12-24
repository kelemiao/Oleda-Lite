package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WalkProgressWatchdogTest {
    @Test
    void activePathStallsWhenDistanceDoesNotImprove() {
        WalkProgressWatchdog watchdog = new WalkProgressWatchdog(4_000L, 0.25);

        watchdog.start(10.0, 1_000L);

        assertFalse(watchdog.stalled(4_999L));
        assertTrue(watchdog.stalled(5_000L));
    }

    @Test
    void progressResetsTheStallWindow() {
        WalkProgressWatchdog watchdog = new WalkProgressWatchdog(4_000L, 0.25);

        watchdog.start(10.0, 1_000L);
        assertTrue(watchdog.record(9.0, 4_500L));
        assertFalse(watchdog.stalled(8_499L));
        assertTrue(watchdog.stalled(8_500L));
    }

    @Test
    void tinyJitterDoesNotCountAsProgress() {
        WalkProgressWatchdog watchdog = new WalkProgressWatchdog(4_000L, 0.25);

        watchdog.start(10.0, 1_000L);
        assertFalse(watchdog.record(9.9, 4_500L));
        assertTrue(watchdog.stalled(5_000L));
    }
}
