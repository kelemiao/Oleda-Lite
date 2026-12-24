package cn.oleda.find.compat;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HudRecoveryTest {
    @Test void dialogRestoresBothF1StatesAfterRepeatedMasks() {
        for (boolean original : new boolean[]{false, true}) {
            var recovery = new HudRecovery();
            var dialog = new Object();
            recovery.holdPreserving(dialog, original);
            recovery.holdPreserving(dialog, true);
            assertTrue(recovery.tick(false));
            recovery.release(dialog);
            assertEquals(original, recovery.tick(!original));
        }
    }
    @Test void normalReturnRepairsAnAlreadyHiddenHudAndRetriesLateWrites() {
        HudRecovery recovery = new HudRecovery();
        Object selector = new Object();
        recovery.hold(selector, false);
        assertFalse(recovery.reconcile(true));
        recovery.release(selector);
        assertFalse(recovery.reconcile(true));
        for (int tick = 0; tick < 5; tick++) recovery.tick(false);
        assertFalse(recovery.reconcile(true), "a late stale restore must be repaired");
    }

    @Test void overlappingCaptureKeepsHudHiddenUntilItsOwnRelease() {
        HudRecovery recovery = new HudRecovery();
        Object selector = new Object(), capture = new Object();
        recovery.hold(selector, false);
        recovery.hold(capture, true);
        recovery.release(selector);
        for (int tick = 0; tick < 50; tick++) assertTrue(recovery.tick(false));
        recovery.release(capture);
        assertFalse(recovery.reconcile(true));
    }

    @Test void repeatedInitializationDoesNotRequireRepeatedReleases() {
        HudRecovery recovery = new HudRecovery();
        Object screen = new Object();
        recovery.hold(screen, true);
        recovery.hold(screen, true);
        recovery.release(screen);
        assertFalse(recovery.reconcile(true));
    }

    @Test void completedRecoveryReturnsControlToPlayersF1() {
        HudRecovery recovery = new HudRecovery();
        Object screen = new Object();
        recovery.hold(screen, true);
        recovery.release(screen);
        for (int tick = 0; tick < 60; tick++) recovery.tick(false);
        assertTrue(recovery.reconcile(true));
    }

    @Test void openSelectorKeepsRecoveringUntilItsLifecycleActuallyEnds() {
        HudRecovery recovery = new HudRecovery();
        Object selector = new Object();
        recovery.hold(selector, false);
        for (int tick = 0; tick < 100; tick++) recovery.tick(false);
        assertFalse(recovery.reconcile(true));
    }
}
