package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CruiseEntryBurstTest {

    @Test
    void inactiveKeepsNormalCadence() {
        CruiseEntryBurst burst = new CruiseEntryBurst();
        assertEquals(1_020L, burst.capInterval(1_020L));
        assertEquals(780L, burst.capHold(780L));
        assertFalse(burst.active());
    }

    @Test
    void capsOnlyTheEntryWindow() {
        CruiseEntryBurst burst = new CruiseEntryBurst();
        assertTrue(burst.start(1_000L));
        assertEquals(600L, burst.capInterval(1_020L));
        assertEquals(550L, burst.capHold(780L));
        assertEquals(300L, burst.capInterval(300L));
        assertEquals(550L, burst.capHold(550L));
    }

    @Test
    void endsAfterSixKicks() {
        CruiseEntryBurst burst = new CruiseEntryBurst();
        assertTrue(burst.start(1_000L));
        for (int i = 0; i < 5; i++) {
            assertEquals(CruiseEntryBurst.End.NONE, burst.noteRelease(false));
            assertEquals(i, burst.kicks());
            assertEquals(CruiseEntryBurst.End.NONE, burst.noteRelease(true));
        }
        assertEquals(CruiseEntryBurst.End.KICKS, burst.noteRelease(true));
        assertFalse(burst.active());
    }

    @Test
    void endsAfterStableTargetSpeed() {
        CruiseEntryBurst burst = new CruiseEntryBurst();
        assertTrue(burst.start(1_000L));
        assertEquals(CruiseEntryBurst.End.NONE, burst.observe(1_500L, 200.0));
        assertEquals(CruiseEntryBurst.End.SPEED, burst.observe(1_750L, 201.0));
        assertFalse(burst.active());
    }

    @Test
    void hardTimeoutAndCancelAreBounded() {
        CruiseEntryBurst burst = new CruiseEntryBurst();
        assertTrue(burst.start(1_000L));
        assertEquals(CruiseEntryBurst.End.TIMEOUT,
                burst.observe(1_000L + CruiseEntryBurst.MAX_MS, 20.0));
        assertTrue(burst.start(10_000L));
        assertEquals(CruiseEntryBurst.End.CANCELLED, burst.cancel());
        assertEquals(CruiseEntryBurst.End.NONE, burst.cancel());
    }
}
