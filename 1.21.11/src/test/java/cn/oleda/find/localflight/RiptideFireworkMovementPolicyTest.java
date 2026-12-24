package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RiptideFireworkMovementPolicyTest {
    @Test
    void restoresNormalWalkingAndSprintOnlyWhileThisModeChargesOnTheClient() {
        assertTrue(RiptideFireworkMovementPolicy.compensate(
                true, true, true, true, false, false, false));
    }

    @Test
    void neverLeaksIntoFlightMenusOtherItemsOrAnInactiveLease() {
        assertFalse(RiptideFireworkMovementPolicy.compensate(
                false, true, true, true, false, false, false));
        assertFalse(RiptideFireworkMovementPolicy.compensate(
                true, false, true, true, false, false, false));
        assertFalse(RiptideFireworkMovementPolicy.compensate(
                true, true, false, true, false, false, false));
        assertFalse(RiptideFireworkMovementPolicy.compensate(
                true, true, true, false, false, false, false));
        assertFalse(RiptideFireworkMovementPolicy.compensate(
                true, true, true, true, true, false, false));
        assertFalse(RiptideFireworkMovementPolicy.compensate(
                true, true, true, true, false, true, false));
        assertFalse(RiptideFireworkMovementPolicy.compensate(
                true, true, true, true, false, false, true));
    }
}
