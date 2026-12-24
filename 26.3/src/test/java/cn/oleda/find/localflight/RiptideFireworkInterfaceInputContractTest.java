package cn.oleda.find.localflight;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The controller talks to Minecraft statics, so its interface branch is pinned
 * as source: it must route a use click through {@link RiptideFireworkScreenPolicy}
 * and never consume it unconditionally.
 */
class RiptideFireworkInterfaceInputContractTest {
    @Test
    void physicalUseInputWhileAnInterfaceIsOpenIsDecidedByThePolicy() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/cn/oleda/find/localflight/RiptideFireworkController.java"));
        int start = source.indexOf("public static boolean handlePhysicalUseInput(");
        assertTrue(start >= 0, "handlePhysicalUseInput must exist");
        int end = source.indexOf("public static void handlePhysicalAttackInput(", start);
        assertTrue(end > start, "handlePhysicalAttackInput must follow handlePhysicalUseInput");
        String body = source.substring(start, end);
        String compact = body.replaceAll("\\s+", " ");

        assertTrue(compact.contains(
                        "return RiptideFireworkScreenPolicy.shouldConsumeUseWhileInterfaceOpen("),
                "the interface branch must delegate the consume decision to the policy");
        assertFalse(compact.contains("cancelWithoutRelease(mc, player); return true;"),
                "the interface branch must never swallow the click unconditionally");
    }
}
