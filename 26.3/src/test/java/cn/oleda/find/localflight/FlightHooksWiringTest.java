package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Two hooks that the flight itself needs lived next to the waypoint UI in the full edition and
 * were almost deleted with it: the screen continuity of the transition and the "leave the task"
 * key chord. Lite keeps both in its own mixin package, and both stay mandatory.
 */
class FlightHooksWiringTest {
    private static final String MAIN = "src/main/java/cn/oleda/find/";

    @Test
    void theTransitionResolvesScreensBeforeVanillaInitialisesThem() throws Exception {
        String hook = read("mixin/FlightScreenMixin.java");
        assertTrue(hook.contains("@Mixin(Gui.class)"), "26.x: the screen lives on Gui");
        assertTrue(hook.contains("@ModifyVariable(method = \"setScreen\", at = @At(\"HEAD\"), argsOnly = true"));
        assertTrue(hook.contains("@Shadow private boolean clientLevelTeardownInProgress;"));
        assertTrue(hook.contains("TakeoffMask.screenForTransition(screen, clientLevelTeardownInProgress)"));
    }

    @Test
    void theLeaveTaskChordIsReadFromRawKeyTransitions() throws Exception {
        String hook = read("mixin/FlightAbortKeyMixin.java");
        assertTrue(hook.contains("@Mixin(KeyboardHandler.class)"));
        assertTrue(hook.contains("method = \"keyPress\", at = @At(\"HEAD\"), cancellable = true"));
        assertTrue(hook.contains("TakeoffMask.handleAbortKey(key.key(), action)"), "the chord handler must be wired");
        assertTrue(hook.contains("ci.cancel()"), "a consumed chord key must not reach any screen");
        assertTrue(read("localflight/TakeoffMask.java").contains("public static boolean handleAbortKey(int key, int action)"));
    }

    @Test
    void bothHooksAreRegisteredAndMandatory() throws Exception {
        String config = Files.readString(Path.of("src/main/resources/oleda.mixins.json"));
        assertTrue(config.contains("\"FlightScreenMixin\""), "registered in the mod's own mixin config");
        assertTrue(config.contains("\"FlightAbortKeyMixin\""), "registered in the mod's own mixin config");
        assertTrue(read("mixin/FlightScreenMixin.java").contains("argsOnly = true, require = 1)"),
                "FlightScreenMixin: a missed target must fail loudly, as it did in the full edition");
        assertTrue(read("mixin/FlightAbortKeyMixin.java").contains("cancellable = true, require = 1)"),
                "FlightAbortKeyMixin: a missed target must fail loudly, as it did in the full edition");
    }

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(MAIN + path), StandardCharsets.UTF_8);
    }
}
