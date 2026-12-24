package cn.oleda.find.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Pins the wiring of the free-camera guard by reading the source, the same way FlightPoseWiringTest does:
 * where it is called from (and where not), and the third-party names it reflects on.
 *
 * 2026-12-20 主人:「灵魂出窍用的是tweakeroo的,当然有可能其他mod也有类似功能,一起适配,直接关掉」,同日纠正时机:
 * 「我让你自动关闭灵魂出窍是让你在下单自动飞行后进入飞行流程前自动关闭灵魂出窍,没有让你在其他时机关闭灵魂出窍
 * (注意这个关闭的时机,要在黑幕完全不透明后自动关闭灵魂出窍)」。
 */
class FreeCamWiringTest {
    private static final Path MAIN = Path.of("src/main/java/cn/oleda/find");
    private static final String BARRIER = "if (preparationPending && (state == State.DISMOUNT || state == State.GEAR_CHECK || state == State.PRE_TRANSIT)) {";
    private static final String OPAQUE = "if (TakeoffMask.isEnabled() && !TakeoffMask.isOpaque()) return;";
    private static final String RELEASE = "if (!cn.oleda.find.compat.FreeCamGuard.releaseAutomaticFlight()) return;";

    /** 按字面数出现次数(不走正则:方法名后面的括号在正则里是分组)。 */
    private static int occurrences(String text, String needle) {
        int n = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + 1)) n++;
        return n;
    }

    @Test
    void theFreeCameraIsClosedAtThePreparationBarrierOnlyOnceTheMaskIsFullyBlack() throws Exception {
        String manager = Files.readString(MAIN.resolve("localflight/LocalFlightManager.java"), StandardCharsets.UTF_8);
        int barrier = manager.indexOf(BARRIER);
        assertTrue(barrier >= 0, "准备闸要找得到");
        int opaque = manager.indexOf(OPAQUE, barrier);
        int release = manager.indexOf(RELEASE, barrier);
        int cleared = manager.indexOf("preparationPending = false;", barrier);
        assertTrue(opaque > barrier, "闸里先等黑幕全不透明");
        assertTrue(release > opaque, "黑了之后才关灵魂出窍");
        assertTrue(cleared > release, "关掉了才放行进入飞行流程");
        assertEquals(1, occurrences(manager, "FreeCamGuard.releaseAutomaticFlight()"),
                "整个流程只在这一处关:别的地方(模式自己飞的时候等)一律不关");
    }

    @Test
    void aNewFlightForgetsWhatThePreviousOneAsked() throws Exception {
        // 上一趟没等到结果就结束的话,旧请求的 5 秒期限不能算到这一趟头上。
        String manager = Files.readString(MAIN.resolve("localflight/LocalFlightManager.java"), StandardCharsets.UTF_8)
                .replaceAll("\\s+", " ");
        // 两处会武装准备闸:下单(start)和补给后的复飞 —— 两处都是「飞行流程要开始了」,都要先清掉上一趟的请求。
        assertEquals(2, occurrences(manager, "preparationPending = true; cn.oleda.find.compat.FreeCamGuard.forgetAsked();"),
                "每次武装准备闸(下单 / 补给后复飞)都紧跟 preparationPending 清掉上一趟的请求");
        assertEquals(2, occurrences(manager, "preparationPending = true;"), "准备闸只有这两处武装");
        String guard = Files.readString(MAIN.resolve("compat/FreeCamGuard.java"), StandardCharsets.UTF_8);
        assertTrue(guard.contains("public static void forgetAsked() {"), "守卫有这个入口");
    }

    @Test
    void theOptInModeNoLongerClosesTheFreeCamera() throws Exception {
        // 1.13.137 在激流烟花模式开着时每个 tick 都关(主人自己飞的时候也关),主人明确不要其它时机。
        String controller = Files.readString(MAIN.resolve("localflight/RiptideFireworkController.java"), StandardCharsets.UTF_8);
        assertFalse(controller.contains("FreeCamGuard"), "激流烟花模式的控制器不再调用守卫");
    }

    @Test
    void nothingElseCallsTheGuard() throws Exception {
        List<String> callers = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(MAIN)) {
            for (Path file : (Iterable<Path>) walk.filter(f -> f.toString().endsWith(".java"))::iterator) {
                if (file.endsWith("FreeCamGuard.java")) continue;
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains("FreeCamGuard")) callers.add(file.toString());
            }
        }
        assertEquals(List.of("src\\main\\java\\cn\\oleda\\find\\localflight\\LocalFlightManager.java"
                .replace('\\', '/')), callers.stream().map(p -> p.replace('\\', '/')).sorted().toList(),
                "只有自动飞行的管理器调用守卫");
    }

    @Test
    void theGuardReflectsOnTheNamesThatWereReadFromTheRealJars() throws Exception {
        // 每一条都是 2026-12-20 反编译核实过的(见 FreeCamGuard 类注释);这里钉住,防止手改。
        String guard = Files.readString(MAIN.resolve("compat/FreeCamGuard.java"), StandardCharsets.UTF_8);
        for (String needle : List.of(
                // Tweakeroo 0.27.9 / 0.29.5 / 0.30.1
                "fi.dy.masa.tweakeroo.config.FeatureToggle", "\"TWEAK_FREE_CAMERA\"", "\"tweakFreeCamera\"",
                "\"getBooleanValue\"", "\"setBooleanValue\", boolean.class", "set.invoke(toggle, false)",
                // Camera Utils 1.1.2
                "de.maxhenkel.camerautils.config.ClientConfig", "getField(\"detached\")", "detached.setBoolean(null, false)",
                // Freecam 1.6.1 / Legacy Freecam 2.0.0
                "net.xolt.freecam.Freecam", "getMethod(\"isEnabled\")", "getMethod(\"disableNextTick\")",
                // FreeCamMC 1.2.0
                "com.kapiteon.freecam.FreeCam", "getField(\"instance\")", "getMethod(\"disable\")",
                // Camera Tweaks 1.11.2
                "cameratweaks.Freecam", "getField(\"pos\")",
                // Easy Freecam 1.1
                "dev.elpu7.easyFreecam.client.FreecamController",
                "getDeclaredMethod(\"disable\", Minecraft.class, boolean.class)", "disable.invoke(null, Minecraft.getInstance(), true)")) {
            assertTrue(guard.contains(needle), "守卫里少了: " + needle);
        }
        assertEquals(7, guard.split("add\\(out, ", -1).length - 1, "七个入口:Tweakeroo、Camera Utils、Freecam ×2、FreeCamMC、Camera Tweaks、Easy Freecam");
    }

    @Test
    void theGuardLogsAndNeverWritesToTheChat() throws Exception {
        // 主人 2026-09-26 的口径:这类灰色提示只进日志,不进聊天。
        String guard = Files.readString(MAIN.resolve("compat/FreeCamGuard.java"), StandardCharsets.UTF_8);
        assertTrue(guard.contains("System.out.println(\"[Oleda][compat] 自动飞行:黑幕不透明后检测到 \""), "关掉了要留一条日志");
        assertFalse(guard.contains("displayClientMessage"), "不进聊天");
        assertFalse(guard.contains("OledaNotifications"), "不弹通知");
        assertFalse(guard.contains("import net.fabricmc.loader.api.FabricLoader"), "不用 FabricLoader:没装的模组靠 ClassNotFound 静默跳过");
    }
}
