package cn.oleda.find.localflight;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The takeoff mask takes the screen over at the moment a flight is ordered. When the order came
 * from a command sent in the chat bar, that happens before vanilla has marked the chat screen as
 * "sent": vanilla (1.21.11 and 26.x alike) treats a chat screen replaced in that state as
 * interrupted and keeps the text of the input box as a chat draft, which is put back the next
 * time the chat is opened. Tester's report of 2026-12-20:
 * 「用xtp发送指令之后 聊天栏内会保留上次xtp的命令」. The mask now drops that draft for vanilla,
 * exactly as vanilla itself does once a command has been sent.
 *
 * Only an order made from the chat bar may drop a draft. The chat bar the player is typing in
 * while a flight is under way (the restock phase leaves the screen to the player) is interrupted
 * by the mask like any vanilla screen would be, and keeps its draft. So the flag travels from the
 * one place that knows where the order came from ({@code LocalFlightManager.start}, whose
 * {@code commandInitiated} is already the "ordered by a chat command" flag used for the chat
 * feedback level) into a second overload of {@code TakeoffMask.show}.
 *
 * TakeoffMask talks to Minecraft statics, so the fix is pinned as source (same device as
 * {@link TakeoffAlignRetryTest}): the screen is identified as the chat bar BEFORE the switch
 * (after it the mask itself is on screen), and the draft is dropped AFTER the switch (vanilla
 * saves it inside the switch). 1.21.11 reads the screen as {@code mc.screen} and the chat as
 * {@code mc.gui.getChat()}; 26.x as {@code mc.gui.screen()} and {@code mc.gui.hud.getChat()}.
 */
class TakeoffMaskChatDraftTest {
    private static final Path MASK = Path.of("src/main/java/cn/oleda/find/localflight/TakeoffMask.java");
    private static final Path MANAGER = Path.of("src/main/java/cn/oleda/find/localflight/LocalFlightManager.java");
    private static final Path CLIENT = Path.of("src/main/java/cn/oleda/find/FastArrivalClient.java");
    private static final Path MAIN = Path.of("src/main/java");

    private static final String FLAGGED = "public static void show(boolean ";
    private static final String PLAIN = "public static void show()";
    private static final String START = "String targetDimension, boolean commandInitiated) {";

    private static final Pattern LOOK = Pattern.compile(
            "boolean fromChat = sentFromChatBar && mc(?:\\.gui\\.screen\\(\\)|\\.screen)"
                    + " instanceof net\\.minecraft\\.client\\.gui\\.screens\\.ChatScreen;");
    private static final Pattern SWITCH = Pattern.compile(
            "\\bmc(?:\\.gui)?\\.setScreen\\(live != null && !live\\.closing \\? live : new TakeoffMask\\(\\)\\);");
    private static final Pattern DROP = Pattern.compile(
            "if \\(fromChat\\) mc\\.gui(?:\\.hud)?\\.getChat\\(\\)\\.discardDraft\\(\\);");
    /** Every call of the mask's show, group 1 = its single argument ("" for the plain overload). */
    private static final Pattern SHOW_CALL = Pattern.compile("TakeoffMask\\.show\\(\\s*([^)]*?)\\s*\\)");

    /** Source of the same length with comments blanked; with {@code literals} string / char
     * literal content is blanked too (newlines kept). Braces that remain are real code. */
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

    /** Never fails on an odd byte: the walk covers every main source file. */
    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    /** The file as code only: comments and literal contents blanked, everything else in place. */
    private static String code(String source) {
        return blanked(source, true);
    }

    /** The member starting at {@code marker} (which must be unique): code only, extent from a
     * brace walk. */
    private static String member(String source, String marker) {
        String code = code(source);
        int start = code.indexOf(marker);
        assertTrue(start >= 0, "missing " + marker);
        assertEquals(-1, code.indexOf(marker, start + 1), "marker is not unique: " + marker);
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
        return code.substring(start, end + 1);
    }

    private static int count(String text, String part) {
        int n = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) n++;
        return n;
    }

    @Test
    void theMaskDropsTheChatDraftItCausedWhenItTakesOverFromTheChatBar() throws IOException {
        String body = member(read(MASK), FLAGGED);
        Matcher look = LOOK.matcher(body);
        Matcher take = SWITCH.matcher(body);
        Matcher drop = DROP.matcher(body);
        assertTrue(look.find(), "the screen replaced by the mask is identified as the chat bar, for a chat bar order only");
        assertTrue(take.find(), "the mask switches the screen");
        assertTrue(drop.find(), "the chat draft vanilla saved during the switch is dropped");
        assertTrue(look.end() < take.start(), "the chat bar is recognised before the switch: afterwards the mask is on screen");
        assertTrue(drop.start() > take.start(), "the draft is dropped after the switch: vanilla saves it inside the switch");
    }

    @Test
    void onlyAnOrderSentFromTheChatBarLetsTheMaskDropADraft() throws IOException {
        String raw = read(MASK);
        String body = member(raw, FLAGGED);
        assertEquals(2, count(body, "sentFromChatBar"),
                "the flag is the parameter, and decides once: on the line that says whether the replaced screen counts");
        String plain = member(raw, PLAIN);
        assertTrue(plain.matches("(?s)public static void show\\(\\) \\{\\s*show\\(false\\);\\s*\\}"),
                "the plain overload (per-tick fallbacks, resume after a restock, point screen, quick panel) never drops a draft");
    }

    @Test
    void startIsTheOnlyCallerThatPassesAFlagAndItPassesTheCommandFlag() throws IOException {
        List<String> flagged = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                Matcher call = SHOW_CALL.matcher(code(read(file)));
                while (call.find()) {
                    if (!call.group(1).isEmpty()) {
                        flagged.add(file.toString().replace('\\', '/') + " -> " + call.group());
                    }
                }
            }
        }
        assertEquals(List.of("src/main/java/cn/oleda/find/localflight/LocalFlightManager.java -> TakeoffMask.show(commandInitiated)"),
                flagged,
                "only the start of a new flight knows whether the order came from the chat bar, and it passes its command flag");
        assertTrue(member(read(MANAGER), START).contains("TakeoffMask.show(commandInitiated);"),
                "the mask shown by start() is told whether this order was made from the chat bar");
    }

    @Test
    void everyOrderTypedInTheChatBarIsFlaggedAsACommandOrder() throws IOException {
        String client = read(CLIENT);
        assertTrue(member(client, "public static void executeXtpc(").contains("null, y, true);"),
                "/xtp orders as a command");
        assertTrue(member(client, "public static boolean interceptCommand(").contains("null, local.get().y(), true);"),
                "an intercepted /tp orders as a command");
        assertTrue(member(client, "public static boolean requestCommandStructureArrival(")
                        .contains("requestStructureArrival(x, z, (double) y, true);"),
                "/xfind 快速到达 orders as a command");
        Matcher local = Pattern.compile("LocalFlightManager\\.start\\(mc,\\s*\\(int\\) Math\\.round\\(target\\.x\\(\\)\\), iy,"
                + " \\(int\\) Math\\.round\\(target\\.z\\(\\)\\), waypoint, dimension,\\s*commandInitiated\\);")
                .matcher(member(client, "private static boolean submitLocal("));
        assertTrue(local.find(), "the command flag is handed to the flight start unchanged");
    }
}
