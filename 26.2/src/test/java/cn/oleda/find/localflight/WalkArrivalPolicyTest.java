package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;

class WalkArrivalPolicyTest {
    private static boolean shouldFallback(boolean hasY, boolean exhausted, boolean timedOut, double horizontal) {
        try {
            Class<?> policy = Class.forName("cn.oleda.find.localflight.WalkArrivalPolicy");
            return (boolean) policy.getMethod("isVerticalTargetFallback", boolean.class, boolean.class,
                    boolean.class, double.class).invoke(null, hasY, exhausted, timedOut, horizontal);
        } catch (ReflectiveOperationException e) {
            return fail("vertical-target arrival fallback is not implemented", e);
        }
    }

    private static boolean shouldFinishNormally(boolean alreadyArrived, boolean hasY, boolean exhausted,
                                                boolean timedOut, double horizontal) {
        try {
            Class<?> policy = Class.forName("cn.oleda.find.localflight.WalkArrivalPolicy");
            return (boolean) policy.getMethod("shouldFinishNormally", boolean.class, boolean.class,
                    boolean.class, boolean.class, double.class)
                    .invoke(null, alreadyArrived, hasY, exhausted, timedOut, horizontal);
        } catch (ReflectiveOperationException e) {
            return fail("walk completion decision is not implemented", e);
        }
    }

    @Test
    void anUnreachableSpecifiedHeightCompletesWhenHorizontalTargetWasReached() {
        assertTrue(shouldFallback(true, true, false, 1.4));
        assertTrue(shouldFallback(true, false, true, 5.9));
        assertFalse(shouldFallback(true, true, false, 6.1));
        assertFalse(shouldFallback(false, true, false, 1.0));
        assertFalse(shouldFallback(true, false, false, 1.0));
    }

    @Test
    void onlyOrdinaryArrivalOrNearbyExplicitHeightFallbackFinishesNormally() {
        assertTrue(shouldFinishNormally(true, false, false, false, 40.0));
        assertTrue(shouldFinishNormally(false, true, true, false, 1.0));
        assertTrue(shouldFinishNormally(false, true, false, true, 6.0));
        assertFalse(shouldFinishNormally(false, true, true, false, 6.01));
        assertFalse(shouldFinishNormally(false, false, true, false, 1.0));
        assertFalse(shouldFinishNormally(false, true, false, false, 1.0));
    }
}
