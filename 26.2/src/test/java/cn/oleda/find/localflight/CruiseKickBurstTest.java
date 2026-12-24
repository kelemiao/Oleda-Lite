package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class CruiseKickBurstTest {

    private final CruiseKickBurst burst = new CruiseKickBurst();
    private static final double DECAY = 0.993;
    private static final double IMPULSE_MPS = 58.3;

    @Test
    void highSpeedFirstKicksAlternateWithNonOverlappingControlWindows() {
        var first = burst.startTrial(1_000, 0, 300.0, -3.0, 3_000);
        assertEquals(CruiseKickBurst.Trial.NONE, burst.startTrial(6_999, 0, 310, 0, 3_000));
        var second = burst.startTrial(7_000, 0, 310, 3.0, 3_000);
        assertNotEquals(CruiseKickBurst.Trial.NONE, first);
        assertNotEquals(CruiseKickBurst.Trial.NONE, second);
        assertNotEquals(first, second);
        assertEquals(first, burst.startTrial(13_000, 0, 310, 0, 3_000));
        assertTrue(TridentReleasePolicy.mayRelease(600, CruiseKickBurst.Trial.CONTROL.holdMs, 12));
        assertFalse(TridentReleasePolicy.mayRelease(600, CruiseKickBurst.Trial.LATE.holdMs, 12));
        assertFalse(TridentReleasePolicy.mayRelease(850, CruiseKickBurst.Trial.LATE.holdMs, 9));
        assertTrue(TridentReleasePolicy.mayRelease(850, CruiseKickBurst.Trial.LATE.holdMs, 16));
    }

    @Test
    void laterKicksAndOutOfBandStartsCannotConsumeTheNextTrial() {
        var none = CruiseKickBurst.Trial.NONE;
        assertEquals(none, burst.startTrial(1_000, 1, 310, 0, 3_000));
        assertEquals(none, burst.startTrial(1_050, 2, 310, 0, 3_000));
        assertEquals(none, burst.startTrial(1_100, 0, 299.9, 0, 3_000));
        assertEquals(none, burst.startTrial(1_150, 0, 310, -3.1, 3_000));
        assertEquals(none, burst.startTrial(1_200, 0, 310, 3.1, 3_000));
        assertEquals(none, burst.startTrial(1_250, 0, 310, 0, 2_500));
        burst.noteRecovery(1_300);
        burst.noteRecovery(2_000);
        assertEquals(none, burst.startTrial(9_999, 0, 310, 0, 3_000));
        assertNotEquals(none, burst.startTrial(10_000, 0, 310, 0, 3_000));
    }

    @Test
    void pairedRecoveriesShortenBurstsForEightSecondsWithoutRenewal() {
        burst.noteRecovery(1_000);
        assertTrue(burst.allowsKick(1_100, 2, 220));
        burst.noteRecovery(19_000);
        assertFalse(burst.allowsKick(20_000, 2, 220));
        assertTrue(burst.allowsKick(20_000, 1, 220));
        assertTrue(burst.allowsKick(20_000, 2, 139));
        burst.noteRecovery(24_350);
        assertFalse(burst.allowsKick(26_999, 2, 220));
        assertTrue(burst.allowsKick(27_000, 2, 220));
        burst.noteRecovery(27_000);
        assertEquals(3, burst.limit(27_000));
        burst.noteRecovery(33_000);
        assertEquals(2, burst.limit(33_000));
    }

    @Test
    void recoveriesSpacedBeyondThePairWindowCannotKeepTwoKicksLatched() {
        burst.noteRecovery(13_699);
        burst.noteRecovery(26_399);
        assertEquals(2, burst.limit(26_399));
        assertEquals(3, burst.limit(34_399));
        burst.noteRecovery(51_300);
        assertEquals(3, burst.limit(51_300));
        burst.noteRecovery(69_300);
        assertEquals(2, burst.limit(69_300));
        burst.noteRecovery(91_649);
        assertEquals(3, burst.limit(91_649));
    }

    @Test
    void isolatedRecoveriesAndNewFlightsKeepThreeKicks() {
        burst.noteRecovery(1_000);
        burst.noteRecovery(19_001);
        assertEquals(3, burst.limit(19_001));
        burst.noteRecovery(25_000);
        assertEquals(2, burst.limit(25_000));
        assertEquals(3, new CruiseKickBurst().limit(25_000));
    }

    @Test
    void startsAsSoonAsNothingIsPending() {
        // r15: the 280 m/s start gate is gone - the burst charges as soon as nothing is pending.
        assertTrue(burst.allowsKick(0, 0, 320.0));
        assertTrue(burst.allowsKick(0, 0, 150.0));
    }

    @Test
    void keepsKickingUntilTheBurstIsFull() {
        assertTrue(burst.allowsKick(0, 1, 320.0));
        assertTrue(burst.allowsKick(0, 2, 200.0));
        assertFalse(burst.allowsKick(0, 3, 200.0));
        assertFalse(burst.allowsKick(0, 4, 180.0));
    }

    @Test
    void rescuesOnlyWhenTheServerStaysSilentAtLowSpeed() {
        assertTrue(burst.allowsKick(0, 3, 139.9));
        assertFalse(burst.allowsKick(0, 3, 140.0));
    }

    @Test
    void holdsTheChargeOnceTheBurstIsFull() {
        assertTrue(burst.allowsKick(0, 0, 219.0));
        assertTrue(burst.allowsKick(0, 2, 182.0));
        assertFalse(burst.allowsKick(0, 3, 182.0));
        assertTrue(burst.allowsKick(0, 3, 139.0));
    }

    @Test
    void waitingForTheHandoverIsNotSilence() {
        assertTrue(CruiseKickBurst.inAnswerGrace(3, 0));
        assertTrue(CruiseKickBurst.inAnswerGrace(1, 1_499));
        assertFalse(CruiseKickBurst.inAnswerGrace(3, 1_500));
        assertFalse(CruiseKickBurst.inAnswerGrace(0, 100));
        assertFalse(CruiseKickBurst.inAnswerGrace(3, -50));
    }

    @Test
    void threeKicksAreOutBeforeTheServerHandsOver() {
        // r15: no start gate - the burst charges as soon as the handover is in, so the three kicks go out
        // around 308 -> 280 -> 254 and the server hands over once the client has decayed to about 166 m/s
        // (here: <= 195, landing ~317).
        double speed = 340.0;
        double[] pending = new double[0];
        int holdingTicks = -1;
        int kicks = 0;
        for (int tick = 0; tick < 300; tick++) {
            speed *= DECAY;
            for (int i = 0; i < pending.length; i++) {
                pending[i] *= DECAY;
            }
            if (pending.length >= 3 && speed <= 195.0) {
                break;
            }
            if (holdingTicks < 0 && burst.allowsKick(0, pending.length, speed)) {
                holdingTicks = 0;
            }
            if (holdingTicks < 0) {
                continue;
            }
            holdingTicks++;
            if (holdingTicks < 14) {
                continue;   // 600 ms hold, two ticks until the server applies the kick
            }
            holdingTicks = -1;
            kicks++;
            assertTrue(burst.allowsKick(0, pending.length, speed));
            pending = Arrays.copyOf(pending, pending.length + 1);
            pending[pending.length - 1] = IMPULSE_MPS;
        }
        assertEquals(3, kicks);
        assertEquals(3, pending.length);
        double landing = speed;
        for (double boost : pending) {
            landing += boost;
        }
        assertTrue(landing >= 300.0, "landing " + landing);
    }
}
