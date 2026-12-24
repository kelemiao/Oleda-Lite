package cn.oleda.find;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 中继邀请可能早于 HTTP 回调到达时，邀请必须被缓存并在回调后重放。 */
class RelayAcceptGateTest {

    @Test
    void buffersInviteBeforeApiCallbackAndReplaysOnlyForSelectedBot() {
        RelayAcceptGate gate = new RelayAcceptGate();
        long token = gate.begin(1_000L, 45_000L);

        assertTrue(gate.buffer(2_000L,
                "[TSL] OlelaNK3 请求你传送到他的位置。(60 秒内有效)"));
        gate.arm(token, 3_000L, "OlelaNK3", 45_000L);

        List<String> replay = gate.drainPending(3_000L,
                (message, bot) -> FastArrivalClient.looksLikeTpaRequestToMe(message, bot));
        assertEquals(List.of("[TSL] OlelaNK3 请求你传送到他的位置。(60 秒内有效)"), replay);
    }

    @Test
    void doesNotReplayInviteFromAnotherBot() {
        RelayAcceptGate gate = new RelayAcceptGate();
        long token = gate.begin(1_000L, 45_000L);
        gate.buffer(2_000L, "[TSL] OlelaNK2 请求你传送到他的位置。(60 秒内有效)");
        gate.arm(token, 3_000L, "OlelaNK3", 45_000L);

        assertTrue(gate.drainPending(3_000L,
                (message, bot) -> FastArrivalClient.looksLikeTpaRequestToMe(message, bot)).isEmpty());
    }

    @Test
    void ignoresLateApiCallbackAfterCancellation() {
        RelayAcceptGate gate = new RelayAcceptGate();
        long token = gate.begin(1_000L, 45_000L);
        gate.clear();

        assertFalse(gate.arm(token, 2_000L, "OlelaNK3", 45_000L));
    }

    @Test
    void prearmsTheWholeRosterBeforeTheWhisperLeaves() {
        RelayAcceptGate gate = new RelayAcceptGate();
        long token = gate.begin(1_000L, 45_000L);

        assertTrue(gate.armAny(token, 1_100L,
                List.of("OlelaNK", "OlelaNK2", "OlelaNK3", "OlelaNK4"), 45_000L));
        assertEquals(List.of("OlelaNK", "OlelaNK2", "OlelaNK3", "OlelaNK4"), gate.botNames());
        assertEquals("OlelaNK3", FastArrivalClient.matchingRelayBot(
                "[TSL] OlelaNK3 请求你传送到他的位置。", gate.botNames()));
    }

    @Test
    void aSecondRelayStartsWithAFreshOneShotWindow() {
        RelayAcceptGate gate = new RelayAcceptGate();
        long first = gate.begin(1_000L, 45_000L);
        assertTrue(gate.arm(first, 1_100L, "OlelaNK3", 45_000L));
        gate.consume();
        assertFalse(gate.isArmed(1_200L), "one relay must not accept an unrelated later invite");

        long second = gate.begin(5_000L, 45_000L);
        assertTrue(gate.arm(second, 5_100L, "OlelaNK4", 45_000L));
        assertFalse(gate.arm(first, 5_200L, "OlelaNK3", 45_000L),
                "a late callback from the previous relay must not replace the new bot");
        assertEquals("OlelaNK4", FastArrivalClient.matchingRelayBot(
                "≡ TSL » OlelaNK4 邀你传送到对方身边（60 秒内有效） [接受] [拒绝]",
                gate.botNames()));
        gate.consume();
        assertFalse(gate.isArmed(5_300L));
    }
}
