package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RiptideFireworkCancelPolicyTest {
    @Test
    void ordinaryReleasedStateNeedsNoCancelPackets() {
        assertEquals(RiptideFireworkCancelPolicy.Action.NONE,
                RiptideFireworkCancelPolicy.action(false, false, true));
    }

    @Test
    void locallyHeldButNotVanillaUsingOnlyNeedsLocalClear() {
        assertEquals(RiptideFireworkCancelPolicy.Action.LOCAL_ONLY,
                RiptideFireworkCancelPolicy.action(true, false, true));
    }

    @Test
    void activeVanillaUseNeedsTheSlotBarrierThatMakesTheServerStopWithoutReleasing() {
        assertEquals(RiptideFireworkCancelPolicy.Action.SLOT_BARRIER,
                RiptideFireworkCancelPolicy.action(true, true, true));
    }

    @Test
    void noAlternateSlotFallsBackToAClientOnlyCancelAndNeverClaimsAReleaseOccurred() {
        assertEquals(RiptideFireworkCancelPolicy.Action.LOCAL_ONLY,
                RiptideFireworkCancelPolicy.action(true, true, false));
    }
}
