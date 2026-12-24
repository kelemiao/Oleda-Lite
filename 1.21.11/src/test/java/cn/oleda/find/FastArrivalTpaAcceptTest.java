package cn.oleda.find;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 快速到达聊天自动同意的消息匹配规则回归。 */
class FastArrivalTpaAcceptTest {

    @Test
    void matchesEnglishEssentialsRequests() {
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OledaNK wants to teleport to you. Type /tpaccept to accept.", "OledaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OledaNK3 wants to teleport to you. Type /tpdeny to refuse.", "OledaNK3"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("[OledaNK] Teleport request - /tpaccept", "OledaNK"));
    }

    @Test
    void matchesChineseRequests() {
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OledaNK 想要传送至你，输入 /tpaccept 接受", "OledaNK"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OledaNK3 想传送到你身边 /tpaccept", "OledaNK3"));
        assertTrue(FastArrivalClient.looksLikeTpaRequestToMe("OledaNK 请求来到你身边", "OledaNK"));
    }

    @Test
    void rejectsUnrelatedMessages() {
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe("OledaNK 挖到了钻石", "OledaNK"));
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe("hello OledaNK!", "OledaNK"));
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe("", "OledaNK"));
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe(null, "OledaNK"));
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe("kelemiao wants to teleport to you", "OledaNK"));
    }

    @Test
    void rejectsOtherPlayersRequestsAboutOurBot() {
        // 消息提到 bot 但内容是别人的 tpa 申请（例如玩家互相申请时提及 bot）不应误匹配
        assertFalse(FastArrivalClient.looksLikeTpaRequestToMe("xiaoming wants to teleport to OledaNK", "OledaNK"));
    }
}