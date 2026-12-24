package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RiptideFireworkInputGateTest {
    @Test
    void physicalPressCapturesAndTriggersExactlyOneImpulse() {
        RiptideFireworkInputGate gate = new RiptideFireworkInputGate();

        var first = gate.press(true);
        var duplicate = gate.press(true);

        assertTrue(first.consume());
        assertTrue(first.trigger());
        assertTrue(duplicate.consume());
        assertFalse(duplicate.trigger());
    }

    @Test
    void keyboardRepeatIsHiddenWithoutProducingAnotherImpulse() {
        RiptideFireworkInputGate gate = new RiptideFireworkInputGate();
        gate.press(true);

        var repeat = gate.repeat(true);

        assertTrue(repeat.consume());
        assertFalse(repeat.trigger());
    }

    @Test
    void startUseFallbackCannotReleaseTheSameCapturedPressTwice() {
        RiptideFireworkInputGate gate = new RiptideFireworkInputGate();
        gate.press(true);

        var fallback = gate.fallback(true, true);

        assertTrue(fallback.consume());
        assertFalse(fallback.trigger());
    }

    @Test
    void startUseFallbackStillHandlesSyntheticUseClicksBeforeAnyPhysicalCapture() {
        RiptideFireworkInputGate gate = new RiptideFireworkInputGate();

        var fallback = gate.fallback(true, true);

        assertTrue(fallback.consume());
        assertTrue(fallback.trigger());
    }

    @Test
    void physicalReleaseIsConsumedSoVanillaCannotEndAnOwnedCharge() {
        RiptideFireworkInputGate gate = new RiptideFireworkInputGate();
        gate.press(true);

        var release = gate.release(true);
        var fallbackAfterRelease = gate.fallback(true, false);

        assertTrue(release.consume());
        assertFalse(release.trigger());
        assertTrue(fallbackAfterRelease.consume());
        assertFalse(fallbackAfterRelease.trigger());
    }

    @Test
    void heldFoodHandoffKeepsChargeAliveUntilTheNextFreshPress() {
        RiptideFireworkInputGate gate = new RiptideFireworkInputGate();

        var automaticHandoff = gate.fallback(true, false);
        var release = gate.release(true);
        var nextPress = gate.press(true);

        assertTrue(automaticHandoff.consume());
        assertFalse(automaticHandoff.trigger());
        assertTrue(release.consume());
        assertFalse(release.trigger());
        assertTrue(nextPress.consume());
        assertTrue(nextPress.trigger());
    }

    @Test
    void releaseClearsCaptureAndDisabledModePassesEveryInputThrough() {
        RiptideFireworkInputGate gate = new RiptideFireworkInputGate();
        gate.press(true);

        var release = gate.release(false);
        var press = gate.press(false);
        var repeat = gate.repeat(false);
        var fallback = gate.fallback(false, true);

        assertFalse(release.consume());
        assertFalse(press.consume());
        assertFalse(press.trigger());
        assertFalse(repeat.consume());
        assertFalse(fallback.consume());
        assertFalse(fallback.trigger());
    }
}
