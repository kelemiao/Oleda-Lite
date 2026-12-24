package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CruiseRecoveryBurstTest {

    @Test
    void inactiveKeepsTunedCadence() {
        CruiseRecoveryBurst burst = new CruiseRecoveryBurst();
        assertEquals(1_020L, burst.capInterval(1_020L));
        assertEquals(780L, burst.capHold(780L));
        assertFalse(burst.active());
    }

    @Test
    void startCapsOnlyTheRecoveryWindow() {
        CruiseRecoveryBurst burst = new CruiseRecoveryBurst();
        assertTrue(burst.start(10_000L));
        assertEquals(600L, burst.capInterval(1_020L));
        assertEquals(550L, burst.capHold(780L));
        assertEquals(320L, burst.capInterval(320L));
        assertEquals(550L, burst.capHold(550L));
    }

    @Test
    void endsAfterSevenKicks() {
        CruiseRecoveryBurst burst = new CruiseRecoveryBurst();
        assertTrue(burst.start(1_000L));
        for (int i = 0; i < 6; i++) {
            assertEquals(CruiseRecoveryBurst.End.NONE, burst.noteRelease(false));
            assertEquals(i, burst.kicks());
            assertEquals(CruiseRecoveryBurst.End.NONE, burst.noteRelease(true));
        }
        assertEquals(CruiseRecoveryBurst.End.KICKS, burst.noteRelease(true));
        assertFalse(burst.active());
        assertEquals(1_020L, burst.capInterval(1_020L));
    }

    @Test
    void seventhKickReleaseFitsInsideHardLimit() {
        long seventhKickRelease = 6 * CruiseRecoveryBurst.INTERVAL_MS
                + CruiseRecoveryBurst.HOLD_MS;
        assertEquals(6_500L, CruiseRecoveryBurst.MAX_MS);
        assertTrue(seventhKickRelease < CruiseRecoveryBurst.MAX_MS);
    }

    @Test
    void endsAfterSpeedIsStableAtTarget() {
        CruiseRecoveryBurst burst = new CruiseRecoveryBurst();
        assertTrue(burst.start(1_000L));
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.observe(1_500L, 200.0));
        assertEquals(CruiseRecoveryBurst.End.SPEED, burst.observe(1_750L, 201.0));
        assertFalse(burst.active());
    }

    @Test
    void speedDipRestartsTheStableWindow() {
        CruiseRecoveryBurst burst = new CruiseRecoveryBurst();
        assertTrue(burst.start(1_000L));
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.observe(1_200L, 205.0));
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.observe(1_300L, 199.0));
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.observe(1_400L, 205.0));
        assertEquals(CruiseRecoveryBurst.End.SPEED, burst.observe(1_650L, 205.0));
    }

    @Test
    void secondCorrectionAfterAcceleratingRestartsKicksWithinOriginalDeadline() {
        CruiseRecoveryBurst burst = new CruiseRecoveryBurst();
        assertTrue(burst.start(120_899));
        for (int i = 0; i < 5; i++) burst.noteRelease(true);
        assertFalse(burst.restartAfterCorrection(123_900));
        assertEquals(5, burst.kicks());
        burst.observe(123_950, 240.7);
        assertTrue(burst.restartAfterCorrection(124_199));
        assertEquals(0, burst.kicks());
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.noteRelease(true));
        assertFalse(burst.restartAfterCorrection(124_500));
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.noteRelease(true));
        assertEquals(2, burst.kicks());
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.observe(125_101, 51.6));
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.observe(127_398, 210));
        assertFalse(burst.restartAfterCorrection(127_399));
        assertEquals(CruiseRecoveryBurst.End.TIMEOUT, burst.observe(127_399, 210));
        assertFalse(burst.restartAfterCorrection(127_400));
    }

    @Test
    void hardTimeoutAndCooldownAreBounded() {
        CruiseRecoveryBurst burst = new CruiseRecoveryBurst();
        assertTrue(burst.start(1_000L));
        assertEquals(CruiseRecoveryBurst.End.TIMEOUT,
                burst.observe(1_000L + CruiseRecoveryBurst.MAX_MS, 20.0));
        // r15: cooldown 1500 ms is measured from the start - a second pullback 5 s later still gets its burst.
        assertEquals(1_500L, CruiseRecoveryBurst.COOLDOWN_MS);
        assertTrue(burst.start(10_000L));
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.observe(10_300L, 205.0));
        assertEquals(CruiseRecoveryBurst.End.SPEED, burst.observe(10_550L, 205.0));
        assertFalse(burst.start(10_600L));
        assertTrue(burst.start(10_000L + CruiseRecoveryBurst.COOLDOWN_MS));
    }

    @Test
    void cancelEndsImmediately() {
        CruiseRecoveryBurst burst = new CruiseRecoveryBurst();
        assertTrue(burst.start(100L));
        assertEquals(CruiseRecoveryBurst.End.CANCELLED, burst.cancel());
        assertFalse(burst.active());
        assertEquals(CruiseRecoveryBurst.End.NONE, burst.cancel());
    }
}
