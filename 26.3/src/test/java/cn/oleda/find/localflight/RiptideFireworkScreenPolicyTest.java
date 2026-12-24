package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RiptideFireworkScreenPolicyTest {
    @Test
    void anOpenInterfaceKeepsItsOwnRightClick() {
        // A vanilla Screen (map context menu, inventory, chat) handles right-clicks itself.
        assertFalse(RiptideFireworkScreenPolicy.shouldConsumeUseWhileInterfaceOpen(true, false, false));
        // The open point selector consumes clicks in its own mouse mixin.
        assertFalse(RiptideFireworkScreenPolicy.shouldConsumeUseWhileInterfaceOpen(false, true, false));
        // Only the selector's closing frames have no owner: keep that press from in-game item use.
        assertTrue(RiptideFireworkScreenPolicy.shouldConsumeUseWhileInterfaceOpen(false, false, false));
        assertFalse(RiptideFireworkScreenPolicy.shouldConsumeUseWhileInterfaceOpen(false, false, true),
                "a release is never consumed");
    }

    @Test
    void openingAScreenMustCancelAnOwnedChargeBeforeVanillaReleasesKeys() {
        assertTrue(RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                true, true, false, true, false, false));
        assertTrue(RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                true, true, false, false, true, false));
        assertTrue(RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                true, true, false, false, false, true),
                "a desynchronised vanilla use latch must still be cancelled");
    }

    @Test
    void openingAnySecondaryInterfaceArmsProtectionBeforeChargeStateSettles() {
        assertTrue(RiptideFireworkScreenPolicy.shouldArmInterfaceReleaseGuard(
                        true, true, false),
                "the mode itself owns future releases even before a charge is visible");
        assertTrue(RiptideFireworkScreenPolicy.shouldArmInterfaceReleaseGuard(
                        true, false, true),
                "automatic flight must retain its existing screen-open cancellation path");
        assertFalse(RiptideFireworkScreenPolicy.shouldArmInterfaceReleaseGuard(
                        false, true, false));
        assertFalse(RiptideFireworkScreenPolicy.shouldArmInterfaceReleaseGuard(
                        true, false, false));
    }

    @Test
    void closingAScreenAndUnownedVanillaUseMustRemainVanilla() {
        assertFalse(RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                false, true, false, true, true, true));
        assertFalse(RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                true, true, false, false, false, false));
        assertFalse(RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                true, false, false, false, false, true),
                "ordinary vanilla trident use is outside this feature's ownership");
    }

    @Test
    void anyScreenTransitionCancelsOwnedUseEvenDuringFlightTakeover() {
        assertTrue(RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                true, false, true, true, true, false));
        assertTrue(RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                true, true, true, true, true, false));
        assertTrue(RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                true, false, true, false, false, true));
    }

    @Test
    void customSelectorKeepsChargeSuppressedAfterItsOneShotScreenHook() {
        assertTrue(RiptideFireworkScreenPolicy.shouldSuppressChargeWhileInterfaceOpen(
                false, true, true, false));
        assertTrue(RiptideFireworkScreenPolicy.shouldSuppressChargeWhileInterfaceOpen(
                false, true, false, true));
        assertFalse(RiptideFireworkScreenPolicy.shouldSuppressChargeWhileInterfaceOpen(
                false, false, true, true));
        assertFalse(RiptideFireworkScreenPolicy.shouldSuppressChargeWhileInterfaceOpen(
                false, false, false, false));
    }

    @Test
    void staleVanillaReleaseIsSwallowedForTheWholeInterfaceLifetime() {
        assertTrue(RiptideFireworkScreenPolicy.shouldSuppressVanillaRelease(
                true, true, true, false));
        assertTrue(RiptideFireworkScreenPolicy.shouldSuppressVanillaRelease(
                true, true, true, false),
                "the custom selector must use the same release guard as vanilla screens");
        assertFalse(RiptideFireworkScreenPolicy.shouldSuppressVanillaRelease(
                false, true, true, false),
                "once no interface is open, vanilla release must be restored");
        assertFalse(RiptideFireworkScreenPolicy.shouldSuppressVanillaRelease(
                true, false, true, false));
        assertFalse(RiptideFireworkScreenPolicy.shouldSuppressVanillaRelease(
                true, true, false, false));
        assertFalse(RiptideFireworkScreenPolicy.shouldSuppressVanillaRelease(
                true, true, true, true),
                "automatic flight keeps its own release ownership");
    }
}
