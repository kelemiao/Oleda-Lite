package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RiptideFireworkSprintPolicyTest {
    @Test
    void maintainsNormalAndPermanentlyForcedSprintDuringTheOwnedCharge() {
        assertTrue(RiptideFireworkMovementPolicy.maintainSprint(
                true, true, true, true, false, false, false,
                true, true, false, true));
        assertTrue(RiptideFireworkMovementPolicy.maintainSprint(
                true, true, true, true, false, false, false,
                true, false, true, true));
    }

    @Test
    void neverForcesSprintWithoutForwardIntentFoodCapacityOrTheOwnedTrident() {
        assertFalse(RiptideFireworkMovementPolicy.maintainSprint(
                true, true, true, true, false, false, false,
                false, true, false, true));
        assertFalse(RiptideFireworkMovementPolicy.maintainSprint(
                true, true, true, true, false, false, false,
                true, true, false, false));
        assertFalse(RiptideFireworkMovementPolicy.maintainSprint(
                true, true, true, false, false, false, false,
                true, true, false, true));
        assertFalse(RiptideFireworkMovementPolicy.maintainSprint(
                false, true, true, true, false, false, false,
                true, true, false, true));
    }

    @Test
    void doesNotLeakThroughMenusOrTheAutomaticFlightLease() {
        assertFalse(RiptideFireworkMovementPolicy.maintainSprint(
                true, true, true, true, true, false, false,
                true, true, false, true));
        assertFalse(RiptideFireworkMovementPolicy.maintainSprint(
                true, true, true, true, false, true, false,
                true, true, false, true));
        assertFalse(RiptideFireworkMovementPolicy.maintainSprint(
                true, true, true, true, false, false, true,
                true, true, false, true));
    }
}
