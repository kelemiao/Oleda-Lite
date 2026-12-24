package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RiptideFireworkModeTest {
    @Test
    void flightSuspensionIsTemporaryAndRestoresTheUsersEnabledState() {
        RiptideFireworkMode mode = new RiptideFireworkMode();

        assertTrue(mode.setEnabled(true));
        assertTrue(mode.active(true));
        assertFalse(mode.active(false), "server authorization is a hard activation gate");
        assertTrue(mode.suspendForFlight());
        assertTrue(mode.enabled());
        assertFalse(mode.active(true));
        assertFalse(mode.suspendForFlight());

        assertTrue(mode.resumeAfterFlight());
        assertTrue(mode.enabled());
        assertTrue(mode.active(true));
        assertFalse(mode.resumeAfterFlight());
    }

    @Test
    void disablingDuringFlightDoesNotLeaveADeferredResume() {
        RiptideFireworkMode mode = new RiptideFireworkMode();

        mode.setEnabled(true);
        mode.suspendForFlight();
        RiptideFireworkMode.DisableResult result = mode.disable();
        assertTrue(result.changed());
        assertTrue(result.preserveFlightInput());
        assertFalse(mode.resumeAfterFlight());
        assertFalse(mode.enabled());
        assertFalse(mode.suspended());
    }

    @Test
    void ordinaryDisableDoesNotClaimAutomaticFlightInputMustBePreserved() {
        RiptideFireworkMode mode = new RiptideFireworkMode();

        mode.setEnabled(true);
        RiptideFireworkMode.DisableResult result = mode.disable();

        assertTrue(result.changed());
        assertFalse(result.preserveFlightInput());
        assertFalse(mode.disable().changed());
    }

    @Test
    void repeatingTheSameSwitchOrResumeIsIdempotent() {
        RiptideFireworkMode mode = new RiptideFireworkMode();

        assertTrue(mode.setEnabled(true));
        assertFalse(mode.setEnabled(true));
        assertTrue(mode.setEnabled(false));
        assertFalse(mode.setEnabled(false));
        assertFalse(mode.resumeAfterFlight());
    }
}
