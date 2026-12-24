package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RelayChatFilterTest {
    private static final long NOW = 1_000_000L;

    @Test
    void relayInviteAndEveryReceiptAreHiddenInsideTheRelayWindow() {
        RelayChatFilter filter = new RelayChatFilter();
        filter.begin(NOW, 45_000L);

        assertTrue(filter.suppress(
                "≡ TSL » OlelaNK3 邀你传送到对方身边（60 秒内有效） [接受] [拒绝]", NOW + 1));
        assertTrue(filter.suppress(
                "≡ TSL » ✔ 已接受 OlelaNK3 的传送请求", NOW + 2));
        assertTrue(filter.suppress(
                "≡ TSL » ✔ 已传送到 OlelaNK3 身边", NOW + 3));
        assertTrue(filter.suppress(
                "≡ TSL » ✔ 已传送到 etltf多物品&工业区", NOW + 4));
        assertTrue(filter.suppress(
                "≡ TSL » ✔ 已回到家「home」", NOW + 4));
        assertTrue(filter.suppress(
                "≡ TSL » ✔ 已传送至 工业岛", NOW + 4));
        assertTrue(filter.suppress(
                "≡ TSL » ✔ 已同意 OlelaNK3 的传送请求", NOW + 4));
        assertTrue(filter.suppress(
                "[TSL] OlelaNK4 请求你传送到他的位置。(60 秒内有效)", NOW + 5));
        assertTrue(filter.suppress(
                "≡ TSL » 已向 OlelaNK 发送传送请求（60 秒内有效）", NOW + 6));
        assertTrue(filter.suppress(
                "≡ TSL » 玩家 OlelaNK3 已自动接受你的 /tpa 请求", NOW + 7));
        assertTrue(filter.suppress(
                "≡ TSL » 未能传送到 OlelaNK 的位置，请稍后再试", NOW + 8));
        assertTrue(filter.suppress(
                "≡ TSL » 没有找到有效的传送请求", NOW + 9));
        assertTrue(filter.suppress(
                "≡ TSL » OlelaNK 让你传送到对方身边（60 秒内有效）", NOW + 10));
        assertTrue(filter.suppress(
                "≡ TSL » OlelaNK 申请传送到你的位置（60 秒内有效）", NOW + 11));
        assertTrue(filter.suppress(
                "≡ TSL » OlelaNK wants you to teleport to them", NOW + 12));
        assertTrue(filter.suppress(
                "≡ TSL » OlelaNK has asked you to teleport to them", NOW + 13));
    }

    @Test
    void unrelatedChatAndExpiredWindowsRemainVisible() {
        RelayChatFilter filter = new RelayChatFilter();
        filter.begin(NOW, 45_000L);

        assertFalse(filter.suppress("≡ TSL » 欢迎来到主城", NOW + 1));
        assertFalse(filter.suppress("OlelaNK3 加入了服务器", NOW + 1));
        assertFalse(filter.suppress("玩家: 已接受你的交易", NOW + 1));
        assertFalse(filter.suppress("≡ TSL » akind 请求加你为好友", NOW + 1));
        assertFalse(filter.suppress(
                "≡ TSL » OlelaNK3 邀你传送到对方身边（60 秒内有效）", NOW + 45_001));
    }

    @Test
    void acceptingExtendsTheWindowPastTheAcceptGate() {
        RelayChatFilter filter = new RelayChatFilter();
        filter.begin(NOW, 2_000L);
        filter.accepted(NOW + 1_000L, "OlelaNK3");

        assertTrue(filter.suppress(
                "≡ TSL » ✔ 已传送到 etltf多物品&工业区", NOW + 20_000L));
    }
}
