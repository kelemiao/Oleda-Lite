package cn.oleda.find;

import java.lang.reflect.Field;
import java.util.List;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FastArrivalMutedInviteTest {
    @Test
    void landingKeepsTheDisplayFilterForLateReceipts() throws Exception {
        Field filterField = FastArrivalClient.class.getDeclaredField("RELAY_CHAT_FILTER");
        filterField.setAccessible(true);
        RelayChatFilter filter = (RelayChatFilter) filterField.get(null);
        filter.clear();
        try {
            FastArrivalClient.beginTransitChatFilter(45_000L);
            FastArrivalClient.cancelRelayAccept();
            long now = System.currentTimeMillis();
            assertTrue(filter.suppress("≡ TSL » ✔ 已传送到 etltf多物品&工业区", now + 1),
                    "landing must not clear the receipt filter");
            FastArrivalClient.clearTransitChatFilter();
            assertFalse(filter.suppress("≡ TSL » ✔ 已传送到 etltf多物品&工业区", now + 2));
        } finally {
            filter.clear();
        }
    }

    @Test
    void relayInviteIsHiddenOnlyAfterTheObserverHasSeenIt() throws Exception {
        String invite = "≡ TSL » OlelaNK3 邀你传送到对方身边（60 秒内有效） [接受] [拒绝]";
        Field gateField = FastArrivalClient.class.getDeclaredField("RELAY_ACCEPT_GATE");
        gateField.setAccessible(true);
        RelayAcceptGate gate = (RelayAcceptGate) gateField.get(null);
        Field filterField = FastArrivalClient.class.getDeclaredField("RELAY_CHAT_FILTER");
        filterField.setAccessible(true);
        RelayChatFilter filter = (RelayChatFilter) filterField.get(null);
        gate.clear();
        filter.clear();
        long token = FastArrivalClient.beginRelayAccept(45_000L);
        try {
            assertFalse(FastArrivalClient.allowGameMessage(Component.literal(invite), false));
            assertTrue(gate.arm(token, System.currentTimeMillis(), "OlelaNK3", 45_000L));
            assertEquals(List.of(invite), gate.drainPending(System.currentTimeMillis(),
                    FastArrivalClient::looksLikeTpaRequestToMe),
                    "display suppression must not discard the invite before the relay gate can consume it");
        } finally {
            gate.clear();
            filter.clear();
        }
    }

    @Test
    void relayInviteIsShownAndStillReachesThePendingRelay() throws Exception {
        // Lite has no introductory prompt, so server chat is never muted. The invite is shown
        // as usual and must still reach the relay gate.
        String invite = "[TSL] OlelaNK3 请求你传送到他的位置。(60 秒内有效)";
        Field field = FastArrivalClient.class.getDeclaredField("RELAY_ACCEPT_GATE");
        field.setAccessible(true);
        RelayAcceptGate gate = (RelayAcceptGate) field.get(null);
        long now = System.currentTimeMillis();
        long token = gate.begin(now, 45_000L);
        try {
            assertTrue(FastArrivalClient.allowGameMessage(Component.literal(invite), false),
                    "nothing mutes server chat in Lite, so the invite is displayed");
            assertTrue(gate.arm(token, System.currentTimeMillis(), "OlelaNK3", 45_000L));
            assertEquals(List.of(invite), gate.drainPending(System.currentTimeMillis(),
                    FastArrivalClient::looksLikeTpaRequestToMe),
                    "showing the invite must not prevent subsequent automatic acceptance");
        } finally {
            gate.clear();
        }
    }
}
