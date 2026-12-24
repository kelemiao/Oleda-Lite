package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * tpa 邀请判定（{@link FastArrivalClient#looksLikeTpaRequestToMe}）——自动同意那扇门的唯一判据。
 *
 * <p>回归背景（2026-09-25 用户实测抓出）：中继传送把 bot 派到位、bot 也发了 /tpahere，
 * 但客户端**没有自动同意**。日志里邀请确实到了：
 * {@code [TSL] OlelaNK3 请求你传送到他的位置。(60 秒内有效) [接受] [拒绝]} ——
 * 是**第三人称**「传送到他的位置」，而原来的词表只有第二人称「传送到你」，于是恒判 false。
 */
class TpaRequestMatchTest {

    @Test
    @DisplayName("本服 TSL 的真实 tpahere 文案必须命中（第三人称「他的位置」）")
    void matchesThisServerWording() {
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe(
                "[TSL] OlelaNK3 请求你传送到他的位置。(60 秒内有效) [接受] [拒绝]", "OlelaNK3"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe(
                "≡ TSL » OlelaNK3 邀你传送到对方身边（60 秒内有效） [接受] [拒绝]", "OlelaNK3"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe(
                "OlelaNK 请求你传送到她的位置。", "OlelaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe(
                "OlelaNK 请求你传送到它的位置", "OlelaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe(
                "OlelaNK 让你传送到对方身边", "OlelaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe(
                "OlelaNK has requested to teleport to you", "OlelaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe(
                "OlelaNK has asked you to teleport to them", "OlelaNK"));
    }

    @Test
    @DisplayName("常见变体仍然命中")
    void matchesCommonVariants() {
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OlelaNK 想传送到你身边", "OlelaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OlelaNK 申请传送到你的位置", "OlelaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OlelaNK 想要传送到你身边", "OlelaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OlelaNK wants to teleport to you", "OlelaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OlelaNK: 请在 60 秒内输入 /tpaccept", "OlelaNK"));
    }

    @Test
    @DisplayName("不是这个 bot 发的、或不是 tpa 请求的，一律不命中")
    void rejectsNoise() {
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe(
                "[TSL] OlelaNK3 请求你传送到他的位置。", "OlelaNK"), "别人的 tpa 不能认");
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe("OlelaNK 加入了服务器", "OlelaNK"));
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe("OlelaNK: 你好", "OlelaNK"));
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe("随便一条聊天", "OlelaNK"));
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe(null, "OlelaNK"));
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe("OlelaNK 请求你传送到他的位置", ""));
    }

    @Test
    @DisplayName("自己的成功回执不能再次触发自动同意")
    void rejectsActionReceipts() {
        for (String receipt : new String[]{
                "≡ TSL » ✔ 已邀请 OlelaNK 传送到你身边（60 秒内有效） [取消请求]",
                "≡ TSL » ✔ 已请求传送到 OlelaNK 身边（60 秒内有效） [取消请求]",
                "≡ TSL » ✔ 已接受 OlelaNK3 的传送请求",
                "≡ TSL » ✔ 已传送到 OlelaNK3 身边",
                "≡ TSL » ✔ 已回到家「home」",
                "≡ TSL » ✔ 已传送至 工业岛",
                "≡ TSL » 已取消发给 OlelaNK 的传送请求",
                "≡ TSL » 已向 OlelaNK 发送传送请求（60 秒内有效）",
                "≡ TSL » 玩家 OlelaNK3 已自动接受你的 /tpa 请求"
        }) {
            assertFalse(FastArrivalClient.looksLikeTpaRequestToMe(receipt, "OlelaNK"), receipt);
        }
    }
}
