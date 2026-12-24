package cn.oleda.find.localflight;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lite ships the riptide firework mode switched off as a feature (user, 2026-12-21: 「激流烟花默认带
 * 但默认关闭需要手动开启功能（开启后才能通过快捷键启用关闭功能）」). Until it is switched on with
 * {@code /xfind 设置 启用激流烟花 开}, the X key only explains itself. Every notice is a vanilla
 * action-bar line; there is no notification card in Lite.
 */
class RiptideFireworkFeatureSwitchTest {
    private static final Pattern MEMBER_END = Pattern.compile("(?m)^    \\}\\r?$");
    private static final String OFF_HINT = "§e[欧乐达] 激流烟花功能未开启：/xfind 设置 启用激流烟花 开";

    @Test void theKeyOnlyExplainsItselfWhileTheFeatureIsOff() throws Exception {
        String compact = member(controller(), "public static void tick(Minecraft mc)").replaceAll("\\s+", " ");

        assertTrue(compact.contains("boolean featureEnabled = cfg != null && cfg.riptideFireworkFeatureEnabled;"),
                "the feature switch must be checked before the key toggles anything");
        assertTrue(compact.contains("} else if (!featureEnabled) { cn.oleda.find.OverlayNotice.actionBar( \"" + OFF_HINT + "\"); }"),
                "pressing X while the feature is off must say how to switch it on");
        assertTrue(compact.contains("} else if (mc.gui.screen() == null) { setEnabled(mc, !mode.enabled()); }"),
                "with the feature on, the key toggles the mode as before");
        assertTrue(compact.contains("if (!featureEnabled) { if (mode.enabled()) { mode.disable(); cancelWithoutRelease(mc, mc.player); }"),
                "turning the feature off drops an already-enabled mode");
    }

    @Test void toggleResultsAreActionBarLines() throws Exception {
        String compact = member(controller(), "private static void setEnabled(Minecraft mc, boolean value)")
                .replaceAll("\\s+", " ");

        assertTrue(compact.contains("cn.oleda.find.OverlayNotice.actionBar(value ? \"§f已切换 激流烟花 为 §a开启\""),
                "switching on must use white text with the state in green");
        assertTrue(compact.contains(": \"§f已切换 激流烟花 为 §c关闭\");"),
                "switching off must use white text with the state in red");
        assertFalse(compact.contains("§a已切换"), "no longer all green");
        assertFalse(compact.contains("§c已切换"), "no longer all red");
    }

    @Test void theGateIsAPlayerInAWorldAndItsWarningIsOneActionBarLine() throws Exception {
        String source = controller();

        assertEquals("private static boolean authorized() { return ClientAccess.ready();",
                member(source, "private static boolean authorized()").replaceAll("\\s+", " ").trim(),
                "Lite: the gate is a player in a world, not a server session");
        String warn = member(source, "private static void warnAuthorization(String detail)").replaceAll("\\s+", " ");
        assertTrue(warn.contains("if (authorizationWarningShown) { return; }"),
                "the gate warning must stay once per loss of the gate");
        assertTrue(warn.contains("cn.oleda.find.OverlayNotice.warning(\"激流烟花暂不可用\", detail);"),
                "the gate warning must be the prefixed action-bar line, with its detail forwarded");
    }

    @Test void gateNoticesDescribeLeavingTheWorldNotAServerSession() throws Exception {
        String source = controller();

        assertEquals(2, source.split("warnAuthorization\\(\"已离开世界，激流烟花已自动关闭\"\\);", -1).length - 1,
                "both automatic shutdowns must name the real Lite reason");
        assertTrue(source.contains("warnAuthorization(\"进入世界后才能启用激流烟花\");"),
                "enabling outside a world must say so");
        assertFalse(source.contains("服务器授权"), "Lite has no server authorization for this feature");
        assertFalse(source.contains("OledaNotifications"), "Lite has no notification cards");
        assertFalse(source.contains("selectorOpen = true"), "Lite has no waypoint selector to wait for");
    }

    private static String controller() throws Exception {
        return Files.readString(Path.of("src/main/java/cn/oleda/find/localflight/RiptideFireworkController.java"));
    }

    private static String member(String source, String marker) {
        int start = source.indexOf("\n    " + marker);
        assertTrue(start >= 0, "RiptideFireworkController must keep a top-level " + marker);
        start++;
        Matcher end = MEMBER_END.matcher(source);
        assertTrue(end.find(start), marker + " must stay a top-level member of the controller");
        return source.substring(start, end.start());
    }
}
