package cn.oleda.find.localflight;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The alignment phase talks to Minecraft statics, so its recovery contract is
 * pinned as source: an unreachable takeoff spot must lead to another spot, not
 * to the end of the flight.
 */
class TakeoffAlignRetryTest {

    /**
     * Source of the same length with comments blanked; with {@code literals}
     * string / char literal content is blanked too (newlines kept). Braces that
     * remain are real code, so a method body can be walked reliably.
     */
    private static String blanked(String source, boolean literals) {
        char[] code = source.toCharArray();
        int n = code.length;
        int i = 0;
        while (i < n) {
            char c = code[i];
            if (c == '/' && i + 1 < n && code[i + 1] == '/') {
                while (i < n && code[i] != '\n') code[i++] = ' ';
            } else if (c == '/' && i + 1 < n && code[i + 1] == '*') {
                while (i < n && !(code[i] == '*' && i + 1 < n && code[i + 1] == '/')) {
                    if (code[i] != '\n') code[i] = ' ';
                    i++;
                }
                if (i < n) {
                    code[i++] = ' ';
                    code[i] = ' ';
                }
            } else if (literals && (c == '"' || c == '\'')) {
                char quote = c;
                code[i++] = ' ';
                while (i < n && code[i] != quote) {
                    if (code[i] == '\\') code[i++] = ' ';
                    if (i < n && code[i] != '\n') code[i] = ' ';
                    i++;
                }
                if (i < n) code[i] = ' ';
            }
            i++;
        }
        return new String(code);
    }

    /** The method starting at {@code marker}: text from the real source, extent from the brace walk. */
    private static String member(String source, String marker) {
        int start = source.indexOf(marker);
        assertTrue(start >= 0, "missing " + marker);
        String code = blanked(source, true);
        int open = code.indexOf('{', start);
        assertTrue(open >= 0, "no body for " + marker);
        int depth = 0;
        int end = -1;
        for (int i = open; i < code.length(); i++) {
            if (code.charAt(i) == '{') depth++;
            else if (code.charAt(i) == '}') {
                depth--;
                if (depth == 0) {
                    end = i;
                    break;
                }
            }
        }
        assertTrue(end >= 0, "unbalanced body for " + marker);
        return source.substring(start, end + 1).replaceAll("\\s+", " ");
    }

    @Test
    void alignmentNeverEndsTheFlightOnItsOwn() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/cn/oleda/find/localflight/LocalFlightManager.java"));
        String align = member(source, "private static void tickAlign(");
        assertTrue(align.contains("retryAlign(mc, p, \"对准超时\")"), "the hard timeout retries first");
        assertTrue(align.contains("retryAlign(mc, p, \"对准无进展\")"), "a stalled approach retries first");
        // 点火失败是另一回事（装备问题），仍然中止；对准本身的问题只换点重试。
        assertFalse(align.contains("abort(mc, \"对准"), "alignment problems retry another spot; they never abort the flight");
        assertTrue(align.contains("ALIGN_STALL_MS"), "convergence is watched, not just timed out");
        assertTrue(align.contains("ALIGN_HOP_VELOCITY"), "a one-block-higher spot needs a hop");
        String retry = member(source, "private static void retryAlign(");
        assertTrue(retry.contains("alignRejected.add(takeoffSpot.asLong())"), "the failed spot is remembered");
        assertTrue(retry.contains("enter(State.TAKEOFF_SCAN)"), "a retry picks another takeoff spot");
        assertTrue(retry.contains("alignRetryCount >= ALIGN_MAX_RETRIES"), "retries are bounded");
        String scan = member(source, "private static void tickTakeoffScan(");
        assertTrue(scan.contains("new TakeoffScan.Session(feet, alignRejected)"),
                "the rescan must skip the spots alignment could not reach");
        assertFalse(blanked(source, false).contains("abort(mc, \"对准超时\")"),
                "no real code path may abort on a bare timeout");
    }
}
