package cn.oleda.find;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 命令标注里的「预计」（2026-12-05）。Lite 只由本机飞：进游戏后走整个 mod 共用的 ETA 模型
 * （{@code QuickEta.localSeconds}，与飞行面板同一套历史系数）；单测环境没有游戏实例，
 * 判不出装备时它返回 -1，交回调用方按服务端 /msg 同源的两段模型算。
 */
class QuickEtaTextTest {

    @Test
    void outsideTheGameItKeepsTheServerSideTwoStageModel() {
        assertEquals(100 / 8.0, FindCommands.quickEtaSeconds(100), 1e-9, "250m 内按地面走");
        assertEquals(2000 / 135.0, FindCommands.quickEtaSeconds(2000), 1e-9, "更远按服务端的鞘翅口径");
    }

    @Test
    void theLocalModelDoesNotGuessOutsideTheGame() {
        assertEquals(-1, QuickEta.localSeconds(2000), 1e-9,
                "没有游戏实例就不猜：交回调用方按服务端口径算");
    }
}
