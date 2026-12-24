package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class TridentReleasePolicyTest {

    @Test
    void lateReleaseAndCatchUpTicksDoNotStartANewChargeImmediately() {
        assertTrue(TridentReleasePolicy.mayRestart(-1, 0, 0));
        assertFalse(TridentReleasePolicy.mayRestart(20, 20, 0));
        assertFalse(TridentReleasePolicy.mayRestart(20, 20, 60));
        assertFalse(TridentReleasePolicy.mayRestart(20, 21, 2));
        assertTrue(TridentReleasePolicy.mayRestart(20, 21, 49));
    }

    @Test
    void releaseWaitsForBothConfiguredHoldAndTenRealUseTicks() throws Exception {
        Class<?> policy = Class.forName("cn.oleda.find.localflight.TridentReleasePolicy");
        Method mayRelease = policy.getDeclaredMethod("mayRelease", long.class, long.class, int.class);
        mayRelease.setAccessible(true);

        assertEquals(false, mayRelease.invoke(null, 1_000L, 500L, 9));
        assertEquals(false, mayRelease.invoke(null, 499L, 500L, 10));
        assertEquals(true, mayRelease.invoke(null, 500L, 500L, 10));
    }

    @Test
    void verticalLaunchPitchIsAnExplicitPolicyValue() throws Exception {
        Class<?> policy = Class.forName("cn.oleda.find.localflight.TridentReleasePolicy");
        Method pitch = policy.getDeclaredMethod("launchPitchDegrees");
        pitch.setAccessible(true);

        assertNotNull(pitch.invoke(null));
        assertEquals(-90.0F, ((Number) pitch.invoke(null)).floatValue(), 0.001F);
    }
}
