package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AscentRecoveryTest {
    @Test void aLargeReversalDuringAscentTriggersRecoveryEvenWhileGliding() {
        assertTrue(AscentRecovery.shouldLand(298, 695, 675, -2));
    }

    @Test void aSmallDipBetweenBoostsOrResumedClimbKeepsAscending() {
        assertFalse(AscentRecovery.shouldLand(298, 695, 691, -.8));
        assertFalse(AscentRecovery.shouldLand(298, 695, 650, 2));
        assertFalse(AscentRecovery.shouldLand(298, 302, 295, -2));
    }
}
