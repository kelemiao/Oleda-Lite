package cn.oleda.find.secure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** 等待授权的提示:先只说「正在等待」,等久了才说明在等机器人私聊验证(2026-12-13 服务端只认私聊验证)。 */
class AuthorizationHintTest {
    private static final long ARMED = 1_000_000L;

    @Test
    void saysOnlyThatAuthorizationIsPendingWhileTheWaitIsShort() {
        assertEquals("正在等待服务器授权", AuthorizationHint.waiting(ARMED, ARMED));
        assertEquals("正在等待服务器授权",
                AuthorizationHint.waiting(ARMED, ARMED + AuthorizationHint.SLOW_MS - 1));
        assertEquals("服务器正在授权，请稍候几秒后再次使用", AuthorizationHint.rejected(ARMED, ARMED));
    }

    @Test
    void explainsTheWhisperCheckAfterALongWaitAndNeverAsksForMovement() {
        assertEquals("正在等待机器人私聊验证，无需移动或转动视角",
                AuthorizationHint.waiting(ARMED, ARMED + AuthorizationHint.SLOW_MS));
        assertEquals("服务器正在等待机器人私聊验证，请稍候后再次使用",
                AuthorizationHint.rejected(ARMED, ARMED + AuthorizationHint.SLOW_MS));
    }

    @Test
    void neverExplainsTheWaitWhenNoSessionWasArmed() {
        assertEquals("正在等待服务器授权", AuthorizationHint.waiting(0L, Long.MAX_VALUE / 2));
        assertEquals("服务器正在授权，请稍候几秒后再次使用",
                AuthorizationHint.rejected(0L, Long.MAX_VALUE / 2));
    }

    @Test
    void noAuthorizationPathTellsThePlayerToMoveOrTurn() throws Exception {
        // 授权不再看移动和视角:提示、界面、会话、下单四处都不许再出现「移动…转动视角 / 反挂机校验」的说法
        for (String file : new String[]{
                "src/main/java/cn/oleda/find/secure/AuthorizationHint.java",
                "src/main/java/cn/oleda/find/onboarding/ClientAccess.java",
                "src/main/java/cn/oleda/find/secure/SecureSession.java",
                "src/main/java/cn/oleda/find/FastArrivalClient.java"}) {
            String text = Files.readString(Path.of(file), StandardCharsets.UTF_8);
            assertFalse(text.contains("请移动至少 1 格"), file);
            assertFalse(text.contains("请先移动至少 1 格"), file);
            assertFalse(text.contains("反挂机校验"), file);
        }
    }

    @Test
    void theClientAsksTheSessionInsteadOfHardCodingAReason() throws Exception {
        // Lite 没有状态卡片：授权状态只在下单入口（FastArrivalClient）问会话。
        String session = Files.readString(
                Path.of("src/main/java/cn/oleda/find/secure/SecureSession.java"), StandardCharsets.UTF_8);
        String client = Files.readString(
                Path.of("src/main/java/cn/oleda/find/FastArrivalClient.java"), StandardCharsets.UTF_8);

        assertTrue(client.contains("SecureSession.authorizationRejected()"));
        assertTrue(session.contains("armedAtMs = System.currentTimeMillis();"), "武装时记下时刻");
        assertEquals(2, session.split(Pattern.quote("armedAtMs = 0L;"), -1).length - 1,
                "解除武装的两条路都要清掉时刻");
    }
}
