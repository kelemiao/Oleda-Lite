package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 飞行中 ETA 的源码契约（2026-12-06 复查）：{@code updateFlightTelemetry} 里哪一段用模型、哪一段退回
 * 「剩余 ÷ 速度」。逐 tick 的计算依赖游戏实例，单测碰不到，所以钉在源码上。
 */
class LocalFlightEtaSourceTest {

    private static final String SOURCE = "src/main/java/cn/oleda/find/localflight/LocalFlightManager.java";

    /** 从签名起到配对的右花括号（字符串 / 字符 / 注释里的括号不算）。 */
    private static String member(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "missing " + signature);
        int depth = 0;
        for (int i = source.indexOf('{', start); i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '"' || c == '\'') {
                for (i++; i < source.length() && source.charAt(i) != c; i++) {
                    if (source.charAt(i) == '\\') i++;
                }
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                i = source.indexOf('\n', i);
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                i = source.indexOf("*/", i + 2) + 1;
            } else if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return source.substring(start, i + 1);
            }
        }
        throw new AssertionError("unbalanced braces: " + signature);
    }

    private static String code(String body) {
        return body.replaceAll("//[^\\n]*", "");
    }

    @Test
    void theModelFeedsEveryStageItCovers() throws Exception {
        String update = code(member(Files.readString(Path.of(SOURCE), StandardCharsets.UTF_8),
                "private static void updateFlightTelemetry("));
        assertTrue(update.contains("FlightEtaModel.inflightSeconds("), "modelled stages go through the model");
        assertTrue(update.contains("FlightEtaModel.smooth(flightEtaSmooth, rawEta,"), "one smoothing entry point");
        assertTrue(update.contains("stage == null || stage == FlightEtaModel.Stage.WALK"),
                "speed-derived values keep the small per-tick step limit");
    }

    @Test
    void theSpeedFallbackIsUsedExactlyOnceAndNeverDuringPreTransit() throws Exception {
        String update = code(member(Files.readString(Path.of(SOURCE), StandardCharsets.UTF_8),
                "private static void updateFlightTelemetry("));
        assertEquals(1, update.split("rawEta = remaining / flightSpeedMps;", -1).length - 1,
                "one remaining-over-speed fallback (the walking stage has its own speed rule)");
        int guard = update.indexOf("&& state != State.PRE_TRANSIT) {");
        int fallback = update.indexOf("rawEta = remaining / flightSpeedMps;");
        // 前传(传送)期间玩家不是自己在赶路:这个商没有意义,边走边下单会闪一下「几十分钟」。
        assertTrue(guard >= 0, "the fallback must exclude the pre-transit state");
        assertTrue(guard < fallback && fallback - guard < 80,
                "…and the guard must sit on the fallback's own condition");
        int branch = update.lastIndexOf("} else if (", guard);
        assertTrue(update.substring(branch, guard).contains("!preFlightState()"),
                "pre-flight states stay on the model (they are covered by it)");
    }

    @Test
    void preFlightStatesAreTheOnesBeforeTakeoff() throws Exception {
        String pre = code(member(Files.readString(Path.of(SOURCE), StandardCharsets.UTF_8),
                "private static boolean preFlightState()"));
        for (String state : new String[]{"State.GEAR_CHECK", "State.TAKEOFF_SCAN", "State.PATH_TO_TAKEOFF", "State.ALIGN"}) {
            assertTrue(pre.contains(state), "pre-flight includes " + state);
        }
    }
}
