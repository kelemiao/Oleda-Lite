package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.InteractionHand;
import org.junit.jupiter.api.Test;

class RiptideFireworkInteractionPolicyTest {
    @Test
    void ownsUseOnlyForAUsableMainHandTridentDuringAnActiveWorldLease() {
        assertTrue(RiptideFireworkInteractionPolicy.ownsUse(
                true, true, true, false, false, false, true));
    }

    @Test
    void foodEmptyHandOffhandAndEveryInactiveLeaseRemainVanilla() {
        assertFalse(RiptideFireworkInteractionPolicy.ownsUse(
                true, false, true, false, false, false, true));
        assertFalse(RiptideFireworkInteractionPolicy.ownsUse(
                true, true, false, false, false, false, true));
        assertFalse(RiptideFireworkInteractionPolicy.ownsUse(
                false, true, true, false, false, false, true));
        assertFalse(RiptideFireworkInteractionPolicy.ownsUse(
                true, true, true, true, false, false, true));
        assertFalse(RiptideFireworkInteractionPolicy.ownsUse(
                true, true, true, false, true, false, true));
        assertFalse(RiptideFireworkInteractionPolicy.ownsUse(
                true, true, true, false, false, true, true));
        assertFalse(RiptideFireworkInteractionPolicy.ownsUse(
                true, true, true, false, false, false, false));
    }

    @Test
    void firstPersonVisualOverrideAppliesOnlyToTheModeOwnedMainHandTrident() {
        assertTrue(RiptideFireworkInteractionPolicy.normalFirstPersonHand(true, true));
        assertFalse(RiptideFireworkInteractionPolicy.normalFirstPersonHand(false, true));
        assertFalse(RiptideFireworkInteractionPolicy.normalFirstPersonHand(true, false));
    }

    @Test
    void punchyCompatibilityReleasesOnlyTheModeOwnedMainHandTridentToVanilla() {
        assertTrue(RiptideFireworkInteractionPolicy.normalFirstPersonHand(
                true, true, InteractionHand.MAIN_HAND));
        assertFalse(RiptideFireworkInteractionPolicy.normalFirstPersonHand(
                true, true, InteractionHand.OFF_HAND));
        assertFalse(RiptideFireworkInteractionPolicy.normalFirstPersonHand(
                false, true, InteractionHand.MAIN_HAND));
        assertFalse(RiptideFireworkInteractionPolicy.normalFirstPersonHand(
                true, false, InteractionHand.MAIN_HAND));
        assertFalse(RiptideFireworkInteractionPolicy.normalFirstPersonHand(
                true, true, null));
    }

    @Test
    void developerToggleControlsOnlyTheChargeHud() {
        assertFalse(RiptideFireworkInteractionPolicy.showChargeHud(
                true, false, true, false, false, true));
        assertTrue(RiptideFireworkInteractionPolicy.showChargeHud(
                true, true, true, false, false, true));
        assertTrue(RiptideFireworkInteractionPolicy.showChargeHud(
                true, true, true, false, true, false));
        assertFalse(RiptideFireworkInteractionPolicy.showChargeHud(
                false, true, true, false, true, true));
        assertFalse(RiptideFireworkInteractionPolicy.showChargeHud(
                true, true, false, false, true, true));
        assertFalse(RiptideFireworkInteractionPolicy.showChargeHud(
                true, true, true, true, true, true));
    }
}
