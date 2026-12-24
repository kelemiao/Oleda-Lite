package cn.oleda.find.localflight;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The takeoff walk talks to Minecraft statics, so the owner's decisions of 2026-12-20 are pinned
 * as source (same device as {@link TakeoffAlignRetryTest}):
 *   1.  a takeoff spot Baritone cannot reach is replaced by the next one; the flight is not aborted;
 *   4.  a drop must be fallable all the way down to the landing cell;
 *   7.  a finished scan is not restarted every frame;
 *   8.  the diagnostics go to the log, not to the screen;
 *   9.  the takeoff walk gets unlimited falling only behind a usable elytra, guarded by the fall watch;
 *  10.  the spot is chosen by cost: one step per move plus 1.2 per block of height difference;
 *  new.  the Loading box's own background is the progress bar (40% opaque white under the animation),
 *        for the walk to the spot and for both walks after landing.
 */
class TakeoffWalkWiringTest {
    private static final Path MANAGER = Path.of("src/main/java/cn/oleda/find/localflight/LocalFlightManager.java");
    private static final Path CONTROLLER = Path.of("src/main/java/cn/oleda/find/localflight/FlightController.java");
    private static final Path HUD = Path.of("src/main/java/cn/oleda/find/FastArrivalHud.java");
    private static final Path SCAN = Path.of("src/main/java/cn/oleda/find/localflight/TakeoffScan.java");

    /** Source of the same length with comments blanked; with {@code literals} string / char
     *  literal content is blanked too (newlines kept). Braces that remain are real code. */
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

    /** The member starting at {@code marker}: real text, extent from a brace walk on blanked code. */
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

    private static String manager() throws Exception { return Files.readString(MANAGER); }
    private static String controller() throws Exception { return Files.readString(CONTROLLER); }
    private static String hud() throws Exception { return Files.readString(HUD); }
    private static String scan() throws Exception { return Files.readString(SCAN); }

    // ── 1. 走不到就换下一个点 ─────────────────────────────────────────────────

    @Test
    void aSpotBaritoneCannotReachIsReplacedByTheNextOne() throws Exception {
        String path = member(manager(), "private static void tickPathToTakeoff(");
        assertTrue(path.contains("switchTakeoffSpot(mc, p, \"Baritone 反复放弃\");"),
                "three abandoned paths switch the spot instead of ending the flight");
        assertFalse(path.contains("abort(mc, \"寻路中断"), "the walk must not abort the flight by itself");
        String swap = member(manager(), "private static void switchTakeoffSpot(");
        assertTrue(swap.contains("alignRejected.add(takeoffSpot.asLong())"), "the unreachable spot is never picked again");
        assertTrue(swap.contains("pathSpotSwitches >= PATH_SPOT_SWITCH_MAX"), "switching is bounded");
        assertTrue(swap.contains("enter(State.TAKEOFF_SCAN)"), "the next spot comes from a rescan");
        assertTrue(swap.contains("endTakeoffWalk();"), "leaving the walk closes the unlimited-fall window");
        assertTrue(swap.contains("System.out.println(\"[Oleda][flight] 起飞点走不到,换下一个: 原因=\""),
                "the switch is written to the log");
    }

    // ── 9. 无限落差 + 下落保护 ────────────────────────────────────────────────

    @Test
    void unlimitedFallingIsOnlyOpenedBehindAUsableElytraAndAlwaysClosedAgain() throws Exception {
        String begin = member(manager(), "private static void beginTakeoffPath(");
        assertTrue(begin.contains("if (canGlide) BaritoneLocal.setUnlimitedFall(true);"),
                "no usable elytra on the chest: the fall limit stays at Baritone's default");
        assertTrue(begin.contains("TakeoffWalkFallGuard.canGlideWith("));
        assertTrue(member(manager(), "private static void endTakeoffWalk(")
                .contains("BaritoneLocal.setUnlimitedFall(false);"), "leaving the walk restores the setting");
        assertTrue(member(manager(), "private static void tickPathToTakeoff(").contains("endTakeoffWalk();"),
                "arriving at the spot closes the window");
        assertTrue(member(manager(), "private static void abort(Minecraft mc, String reason, boolean announce)")
                .contains("endTakeoffWalk();"), "an abort closes the window too");
        assertTrue(member(manager(), "private static void enter(State s)")
                .contains("if (s != State.PATH_TO_TAKEOFF) endTakeoffWalk();"),
                "leaving the walk state by any other road closes the window too");
    }

    @Test
    void theFallWatchOpensSteersAndClosesTheElytra() throws Exception {
        String watch = member(manager(), "private static void tickTakeoffFallGuard(");
        assertTrue(watch.contains("p.startFallFlying();"));
        assertTrue(watch.contains("START_FALL_FLYING"), "the server is told as well, like the landing walk does");
        assertTrue(watch.contains("TakeoffWalkFallGuard.shouldOpenElytra("));
        assertTrue(watch.contains("LandingDescent.safeSpeed("), "the descent speed is capped by the gap to the ground");
        assertTrue(watch.contains("p.stopFallFlying();"), "on the ground the elytra is closed for Baritone");
        String path = member(manager(), "private static void tickPathToTakeoff(");
        assertTrue(path.contains("tickTakeoffFallGuard(mc, p, now);"), "the watch runs every tick of the walk");
        assertTrue(path.contains("if (p.isFallFlying()) return;"),
                "no arrival / retry handling while gliding: alignment only works on the ground");
    }

    // ── 7. 扫完不再每帧重扫 ───────────────────────────────────────────────────

    @Test
    void aFinishedScanIsOnlyRepeatedWhileChunksAreStillLoading() throws Exception {
        String tick = member(manager(), "private static void tickTakeoffScan(");
        assertTrue(tick.contains("if (now >= takeoffRescanAt && !radiusChunksLoaded(mc.level, feet)) {"),
                "a finished scan is repeated only when unloaded chunks could still change the answer");
        assertFalse(tick.contains("// 重新从脚下扫一遍"), "the old unconditional restart is gone");
    }

    @Test
    void aScanThatIsStillMakingProgressIsNotCutOffByTheRetryWindow() throws Exception {
        // 2026-12-20(第 7 条的配套):每帧只给 4ms,扫完 96 格半径要十几秒;6 秒窗口只管「扫完了还没找到」的等待。
        // 没扫完、没到节点上限就继续扫,绝对上限 SCAN_HARD_LIMIT_MS;中止时如实说扫了多久。
        String source = manager();
        assertTrue(source.contains("private static final long SCAN_HARD_LIMIT_MS = 45_000L;"));
        String tick = member(source, "private static void tickTakeoffScan(");
        int keep = tick.indexOf("if (!takeoffScanSession.done && now - stateEnterAt < SCAN_HARD_LIMIT_MS) {");
        assertTrue(keep >= 0, "a scan in progress outlives the 6 second window");
        int giveUp = tick.indexOf("abort(mc, \"找不到起飞点(");
        assertTrue(keep < giveUp, "the keep-scanning branch stands before the give-up handling");
        assertTrue(tick.contains("+ (now - stateEnterAt + 999) / 1000 + \"s)\""), "the abort says how long it really scanned");
    }

    // ── 8. 诊断只进日志 ───────────────────────────────────────────────────────

    @Test
    void theDiagnosticsGoToTheLog() throws Exception {
        String report = member(manager(), "private static void logTakeoffScanEmpty(");
        assertTrue(report.contains("System.out.println("));
        assertTrue(report.contains("session.stop()") && report.contains("session.nodes()"),
                "the report names why the scan stopped and how far it got");
        // twice: when the scan comes back empty, and once more before giving up if it was still running
        assertEquals(2, member(manager(), "private static void tickTakeoffScan(")
                .split("logTakeoffScanEmpty\\(mc, feet\\);", -1).length - 1, "both call sites report");
        assertTrue(member(manager(), "private static void tickTakeoffScan(")
                .contains("起飞点选定 来源=扫描"), "the chosen spot is logged with its height difference");
    }

    // ── 10. 按代价取最小;4. 下落一路通畅 ───────────────────────────────────────

    @Test
    void theSpotIsChosenByCostAndDropsMustBeFallable() throws Exception {
        String source = scan();
        assertTrue(source.contains("public static final double HEIGHT_STEP_COST = 1.2;"));
        assertTrue(source.contains("return 5L + 6L * Math.abs(dy);"), "one step per move plus 1.2 per block of height");
        assertTrue(source.contains("public static final int DROP_MAX = 20;"), "the owner keeps the 20-block drop");
        assertTrue(source.contains("for (int y = to.getY() + 2; y <= from.getY(); y++) {"),
                "the whole fall column down to the landing cell must be clear");
        int register = source.indexOf("best.put(key, cost);");
        int walkable = source.indexOf("if (!walkableStep(level, pos, next)) continue;");
        assertTrue(register > walkable, "a cell is registered only after it was found walkable from that side");
    }

    // ── 新. Loading 盒背景当进度条 ──────────────────────────────────────────────

    @Test
    void theLoadingBoxItselfIsTheProgressBarUnderneathTheAnimation() throws Exception {
        // 2026-12-20 主人:「我的意思是整个 loading 动画的背景当进度条本体,40% 不透明的白色在内部进行进度显示,
        // 图层在动画下方,不是说位置在下方」—— 盒子下方那条 3px 细条撤掉;整块盒底当进度条,画在扫光和文字的下面。
        String source = hud();
        assertTrue(source.contains("LOADING_BOX_FILL_OPACITY = 0.40f;"), "40% 不透明的白");
        assertFalse(source.contains("drawTakeoffPathBar("), "盒子下方那条细进度条已经撤掉");
        assertFalse(source.contains("TAKEOFF_PATH_BAR"), "它的常量一起撤掉");
        assertFalse(source.contains("box[3] + 3"), "盒子下面不再画任何进度条");
        String sweep = member(source, "private static void drawLoadingSweep(");
        int gate = sweep.indexOf("if (progress >= 0) {");
        int track = sweep.indexOf("graphics.fill(boxL, boxT, boxR, boxB, barColor(LOADING_BOX_TRACK_OPACITY, f));");
        int fill = sweep.indexOf("graphics.fill(boxL, boxT, boxL + fill, boxB, barColor(LOADING_BOX_FILL_OPACITY, f));");
        int text = sweep.indexOf("cn.oleda.find.HudText.draw(graphics, mc.font, text, tx, ty,");
        assertTrue(sweep.contains("LocalFlightManager.loadingBoxProgress();"), "读数来自飞行流程");
        assertTrue(gate > 0 && track > gate, "这一段没有可显示的进度时什么都不画;有的话整块盒底是底槽");
        assertTrue(fill > track, "40% 的白按进度从左往右填,在盒子矩形里");
        assertTrue(text > fill, "都画在动画(文字 + 扫光)的下面");
    }

    @Test
    void theProgressReadingCoversTheWalkAndStaysFullThroughAlignment() throws Exception {
        String reading = member(manager(), "public static double takeoffPathProgress(");
        assertTrue(reading.contains("if (!takeoffPathShown) return -1;"), "no walk this flight: no bar");
        assertTrue(reading.contains("state == State.PATH_TO_TAKEOFF"));
        assertTrue(reading.contains("state == State.ALIGN ? 1 : -1"), "full while aligning, gone after take-off");
    }

    @Test
    void theReadingAlsoCoversBothWalksAfterLanding() throws Exception {
        // 2026-12-20 主人:「另外给降落后的寻路收尾也加入这个进度显示」:近距离不飞直接走过去的那一段,
        // 和飞完落地后的步行段,读的是同一种进度(离目标还剩多少 / 出发时有多远)。
        String manager = manager();
        String box = member(manager, "public static double loadingBoxProgress(");
        assertTrue(box.contains("double takeoff = takeoffPathProgress();"));
        assertTrue(box.contains("if (takeoff >= 0) return takeoff;"), "起飞前那一段仍用预载起飞点的读数");
        assertTrue(box.contains("if (state == State.WALK_TO_TARGET && walkTarget != null) {"), "近距离不飞直接走的那一段");
        assertTrue(box.contains("WalkProgress.fraction(walkDistance(p, walkTarget), walkStartDist);"));
        assertTrue(box.contains("return controller == null ? -1 : controller.walkToTargetProgress();"), "飞完落地后的寻路收尾");
        assertTrue(member(manager, "private static void beginTransitWalk(").contains("walkStartDist = WalkProgress.start("),
                "走之前先记下出发距离");
        assertTrue(member(manager, "private static void clearFlightState()").contains("walkStartDist = 0;"),
                "一趟的状态清空时一起清掉(reset 和补给后的复飞都走它)");

        String controller = controller();
        assertTrue(member(controller, "private void tickWalkToTarget(")
                .contains("walkStartDist = WalkProgress.start(walkDistance(p, walkGoal()));"), "落地步行开始时记下出发距离");
        String walk = member(controller, "public double walkToTargetProgress(");
        assertTrue(walk.contains("phase != Phase.WALK_TO_TARGET || !walkStarted"), "不在步行段给 -1");
        assertTrue(walk.contains("WalkProgress.fraction(walkDistance(p, walkGoal()), walkStartDist);"));
        assertTrue(member(controller, "private void endWalk()").contains("walkStartDist = 0;"), "离开步行段清掉");
    }
}
