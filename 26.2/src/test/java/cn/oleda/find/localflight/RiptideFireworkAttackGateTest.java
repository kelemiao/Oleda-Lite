package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RiptideFireworkAttackGateTest {
    @Test
    void attackInterruptsOnceAndResumesOnlyAfterRelease() {
        var gate = new RiptideFireworkAttackGate();

        assertEquals(
                RiptideFireworkAttackGate.Action.CANCEL_AND_HOLD,
                gate.update(true, true, true));
        assertEquals(
                RiptideFireworkAttackGate.Action.HOLD,
                gate.update(true, false, true));
        assertEquals(
                RiptideFireworkAttackGate.Action.RESUME,
                gate.update(true, false, false));
        assertEquals(
                RiptideFireworkAttackGate.Action.NONE,
                gate.update(true, false, false));
    }

    @Test
    void leavingRiptideModeDropsAnyPendingAttackRecovery() {
        var gate = new RiptideFireworkAttackGate();
        assertEquals(
                RiptideFireworkAttackGate.Action.CANCEL_AND_HOLD,
                gate.update(true, true, true));
        assertEquals(
                RiptideFireworkAttackGate.Action.NONE,
                gate.update(false, false, false));
        assertEquals(
                RiptideFireworkAttackGate.Action.NONE,
                gate.update(true, false, false));
    }
}
