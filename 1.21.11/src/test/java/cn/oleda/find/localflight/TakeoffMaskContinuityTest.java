package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class TakeoffMaskContinuityTest {
    private static final String MAIN = "src/main/java/cn/oleda/find/";

    @Test
    void nullAndTerrainLoadingRestoreTheSameLivePhaseBeforeAnyFrame() throws Exception {
        Object phase = new Object();
        Object terrainLoading = new Object();
        assertSame(phase, choose(null, phase, false, true));
        assertSame(phase, choose(terrainLoading, phase, true, true));
        assertSame(phase, choose(phase, phase, false, true));
    }

    @Test
    void otherScreensAndUnavailableFlightsKeepTheirOriginalTransition() throws Exception {
        Object phase = new Object();
        Object disconnectOrDialog = new Object();
        assertSame(disconnectOrDialog, choose(disconnectOrDialog, phase, false, true));
        assertNull(choose(null, phase, false, false), "closing/dismissed/dead/disconnected must be able to return to vanilla");
        assertSame(disconnectOrDialog, choose(disconnectOrDialog, phase, true, false));
        assertNull(choose(null, null, false, true), "never manufacture a new transparent phase");
    }

    @Test
    void screenSelectionHappensAtSetScreenEntryWithoutAnInitReentry() throws Exception {
        String lifecycle = read("mixin/FlightScreenMixin.java");
        assertTrue(lifecycle.contains("@ModifyVariable") && lifecycle.contains("method = \"setScreen\"")
                && lifecycle.contains("@At(\"HEAD\")") && lifecycle.contains("argsOnly = true"));
        assertTrue(lifecycle.contains("clientLevelTeardownInProgress"));
        assertTrue(lifecycle.contains("TakeoffMask.screenForTransition(screen, clientLevelTeardownInProgress)"));
        assertFalse(read("OledaFind.java").contains("ScreenEvents.AFTER_INIT.register("),
                "a nested setScreen during loading init leaves the outer transition running");
        String mask = read("localflight/TakeoffMask.java");
        assertTrue(mask.contains("!live.closing"));
        assertTrue(mask.contains("mc.player.isDeadOrDying()"));
        assertTrue(mask.contains("mc.getConnection().getConnection().isConnected()"));
        assertTrue(mask.contains("TakeoffMaskContinuity.select("));
    }

    private static Object choose(Object requested, Object live, boolean loading, boolean allowed) throws Exception {
        // Reflect so the missing policy produces a RED test rather than a compilation error.
        Class<?> policy = Class.forName("cn.oleda.find.localflight.TakeoffMaskContinuity");
        var choose = policy.getDeclaredMethod("select", Object.class, Object.class, boolean.class, boolean.class);
        choose.setAccessible(true);
        return choose.invoke(null, requested, live, loading, allowed);
    }

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(MAIN + path), StandardCharsets.UTF_8);
    }
}
