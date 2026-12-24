package cn.oleda.find.town;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 小镇功能纯逻辑测试（2026-09-24）：
 * ① {@link TownCommandWatcher#classify} 的命令解析（首词精确匹配，/sethome 不算）；
 * ② {@link TownTransitPlanner#plan} 的点位比对 —— 排序依据是
 *    <b>候选到目标的三维距离（含落差）</b>，只受「省得够多」这一条门槛约束。
 */
class TownTransitPlannerTest {
    @DisplayName("飞行中强制跳过当前位置这条自身点，仍选择最近的真实传送候选")
    @Test
    void airbornePlanningAlwaysUsesTheNearestRealTransitPoint() {
        var near = new TownTransitPlanner.Candidate("phome 近", "近", 80, 65, 0,
                "overworld", 80, 10);
        var far = new TownTransitPlanner.Candidate("phome 远", "远", 300, 65, 0,
                "overworld", 300, 10);

        assertNull(TownTransitPlanner.plan(List.of(near, far), List.of(), 0, 0, 65,
                "overworld", 5, false).teleport(),
                "普通地面路径不应为了 5 格目标强行绕去 80 格外的点位");
        assertEquals(near, TownTransitPlanner.planAirborne(
                List.of(far, near), List.of(), 0, 0, 65,
                "overworld", 5, false).teleport(),
                "飞行中当前位置被视为自身点，必须改用最近的真实传送候选");
    }

    @Test
    void restrictedPointIsOnlyADestinationWithinTwoHundredHorizontalBlocks() {
        var point = new TownTransitPlanner.Candidate("relay:nk34:phome:22", "刷沙机收集",
                0, 12, 0, "the_end", 600, 700, true);
        var options = List.of(point);
        assertEquals(point, TownTransitPlanner.plan(options, List.of(), 120, 160, 612,
                "the_end", 700, true).teleport());
        assertNull(TownTransitPlanner.plan(options, List.of(), 120, 161, 612,
                "the_end", 700, true).teleport());
        assertNull(TownTransitPlanner.plan(options, List.of(), 0, 0, 12,
                "overworld", 700, true).teleport());
    }

    @Test
    void cloudPointEnclosureRoleComesFromServerMetadataNotItsDisplayName() {
        TownPoints.setDetectedTown("椰汁橙");
        try {
            TownPoints.applyCloud(List.of("椰汁橙"), List.of(
                    new TownPoints.CloudPoint("nk12:phome:13", "换色刷沙机", "nk12", "phome",
                            "换色刷沙机", 12091.59, 2, 7230.67, "overworld", true),
                    new TownPoints.CloudPoint("nk34:phome:22", "(禁止删除)刷沙机收集", "nk34", "phome",
                            "(禁止删除)刷沙机收集", 154.48, 12, 17.29, "the_end", false)),
                    List.of());

            var points = TownTransitPlanner.candidatesFromState(0, 0, 0, 0, Double.NaN);
            var enclosed = points.stream()
                    .filter(c -> "nk12:phome:13".equals(c.pointKey()))
                    .findFirst().orElseThrow();
            var openAir = points.stream()
                    .filter(c -> "nk34:phome:22".equals(c.pointKey()))
                    .findFirst().orElseThrow();

            assertTrue(enclosed.walkOnly(), "换色刷沙机必须遵循服务器下发的封闭点标记");
            assertFalse(openAir.walkOnly(), "露天刷沙机收集不能因为名字含刷沙机就被降级成步行点");
        } finally {
            TownPoints.clearSession();
            TownPoints.setDetectedTown("");
        }
    }

    @Test
    void escapingAnEnclosureCanUseANextPointEvenIfItCostsMoreThanDirectFlight() {
        var next = new TownTransitPlanner.Candidate("phome 外面", "外面", 200, 65, 0,
                "overworld", 200, 50);
        var options = List.of(next);
        assertNull(TownTransitPlanner.plan(options, List.of(), 0, 0, 65,
                "overworld", 150, false).teleport());
        assertEquals(next, TownTransitPlanner.plan(options, List.of(), 0, 0, 65,
                "overworld", 150, false, true).teleport());
    }

    // ── ① 命令解析 ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("命令解析：/home、带编号 home、/phome 名字、/ts 命中；/sethome 等不命中")
    void classifyCommands() {
        assertArrayEquals(new String[]{"home", "home"}, TownCommandWatcher.classify("/home"));
        assertArrayEquals(new String[]{"home", "home 1"}, TownCommandWatcher.classify("home 1"));
        assertArrayEquals(new String[]{"phome", "刷石机"}, TownCommandWatcher.classify("/phome 刷石机"));
        assertArrayEquals(new String[]{"phome", "(禁止删除)潮汐亭基地"},
                TownCommandWatcher.classify("/phome (禁止删除)潮汐亭基地"));
        assertArrayEquals(new String[]{"ts", ""}, TownCommandWatcher.classify("/ts"));

        assertNull(TownCommandWatcher.classify("/sethome"), "sethome 绝不能命中 home");
        assertNull(TownCommandWatcher.classify("/delhome"), "delhome 不命中");
        assertNull(TownCommandWatcher.classify("/homes"), "homes 不命中");
        assertNull(TownCommandWatcher.classify("/tspawn"), "tspawn 不命中 ts");
        assertNull(TownCommandWatcher.classify("/ts 1"), "带参数的 ts 不认（防误伤别的插件）");
        assertNull(TownCommandWatcher.classify("/phome"), "phome 缺名字不认");
        assertNull(TownCommandWatcher.classify("/tp 1 2 3"));
        assertNull(TownCommandWatcher.classify(""));
        assertNull(TownCommandWatcher.classify(null));
    }

    // ── ② 点位比对 ──────────────────────────────────────────────────────────

    /** 直接给「到目标距离」的工厂（fromPlayer 只影响日志，给个大数表示玩家不在点上）。 */
    private static TownTransitPlanner.Candidate cand(String command, double x, double z,
                                                     String dim, double toTarget) {
        return new TownTransitPlanner.Candidate(command, command, x, 0, z, dim, toTarget, 999);
    }

    /** 带 y / 玩家距离的完整工厂。 */
    private static TownTransitPlanner.Candidate cand(String command, double x, double y, double z,
                                                     String dim, double toTarget, double fromPlayer) {
        return new TownTransitPlanner.Candidate(command, command, x, y, z, dim, toTarget, fromPlayer);
    }

    @Test
    @DisplayName("近程：省不到 100 格不传；省得够就传（不再有「直达 <1500 一律不传」的地板）")
    void shortTripNeedsBiggerSaving() {
        // 直达 1200、点位离目标 1150 → 只省 50 < MIN_SAVING_SHORT(100)：不传
        // （2026-09-26 用户口径：门槛从 600 降到 100 —— 本地传送实测只要 0.4~0.6s，
        //   600 会把大量「点位就在目标旁边」的近程最优解整条枪毙）
        assertNull(TownTransitPlanner.plan(List.of(cand("phome 远点", 0, 0, "overworld", 1150)),
                List.of(), 100000, 100000, Double.NaN, "overworld", 1200, false).teleport());
        // 直达 1200、点位离目标 800 → 省 400 ≥ 100：传
        assertEquals("phome 中距点", TownTransitPlanner.plan(
                List.of(cand("phome 中距点", 0, 0, "overworld", 800)),
                List.of(), 100000, 100000, Double.NaN, "overworld", 1200, false).teleport().command());
        // 直达 1200、点位就在目标旁 3.5 格 → 省 1196.5 ≫ 100：传
        assertEquals("phome 目标旁", TownTransitPlanner.plan(
                List.of(cand("phome 目标旁", 0, 0, "overworld", 3.5)),
                List.of(), 100000, 100000, Double.NaN, "overworld", 1200, false).teleport().command());
        // 回归（独立复核坐实的场景）：直达 1400.5、点位离目标 3.5 —— 旧 MIN_DIRECT_DIST 地板
        // 会把这条最优解**整条枪毙**（一条候选都不看），白飞 1400 格 ≈ 5.6s。
        assertEquals("phome 潮汐亭基地", TownTransitPlanner.plan(
                        List.of(cand("phome 潮汐亭基地", 1397, 130, 0.5, "overworld", 3.5, 1400.5)),
                        List.of(), 1400.5, 0.5, 130.0, "overworld", 1400.5, false).teleport().command());
    }

    @Test
    @DisplayName("取「离目标最近」的那个（排序只看 toTarget）")
    void picksNearestToTarget() {
        var plan = TownTransitPlanner.plan(List.of(
                        cand("phome 远的", 0, 0, "overworld", 900),
                        cand("phome 近的", 0, 0, "overworld", 300),
                        cand("ts", 0, 0, "overworld", 5000)),
                List.of(), 100000, 100000, Double.NaN, "overworld", 4000, false);
        assertEquals("phome 近的", plan.teleport().command());
    }

    /**
     * 回归（2026-09-24 用户抓出）：曾有一条 `MIN_HOP=32` 的门槛，本意是「玩家站在点上」，
     * 实际却拿「候选到目标」的距离去比 —— 于是离目标 32 格以内的点位（正是最优解）全被枪毙。
     * 现场：cxt 多物品仓库 目标旁 3 格的潮汐亭被跳过，改传 1127 格外的 home，多花 ~11s。
     */
    @Test
    @DisplayName("回归：离目标 3 格的点必须胜出（不许再被任何'脚下点'门槛枪毙）")
    void nearestToTargetWinsEvenWhenVeryCloseToTarget() {
        var plan = TownTransitPlanner.plan(List.of(
                        // 潮汐亭：离目标仅 3 格（几乎就在目标上），离玩家 1100 格
                        cand("phome 潮汐亭", 5847, 130, 28167, "overworld", 3, 1100),
                        // home：离玩家很近(60 格)，但离目标 1127 格
                        cand("home:home", 5898, 201, 27045, "overworld", 1127, 60)),
                List.of(), 5848.5, 28170.5, 130.0, "overworld", 6000, false);
        assertEquals("phome 潮汐亭", plan.teleport().command(),
                "离目标最近的必须被选中，与它离玩家多远无关");
    }

    @Test
    @DisplayName("落差参与选点：cost 是 sqrt(水平² + dy²)")
    void dropCounts() {
        // xz=500(3-4-5)、|dy|=300 → 583.1
        assertEquals(583.0952, TownTransitPlanner.cost(300, 400, 0, 0, 130, 430.0), 1e-3);
        assertEquals(583.0952, TownTransitPlanner.cost(300, 400, 0, 0, 430, 130.0), 1e-3);
        // y 为 NaN（无指定 y 的 2D 语义）→ 退化为纯水平
        assertEquals(500.0, TownTransitPlanner.cost(300, 400, 0, 0, 0, Double.NaN), 1e-6);

        // 落差把它顶到更远 → 输给「水平更远但零落差」的那个
        var plan = TownTransitPlanner.plan(List.of(
                        cand("phome 水平近但落差大", 100, -400, 0, "overworld", 510, 999),
                        cand("phome 水平远但零落差", 300, 130, 0, "overworld", 300, 999)),
                List.of(), 0, 0, 130.0, "overworld", 3000, false);
        assertEquals("phome 水平远但零落差", plan.teleport().command());
    }

    @Test
    @DisplayName("维度必须与目标一致（minecraft: 前缀归一化后比较）")
    void dimensionMustMatch() {
        var plan = TownTransitPlanner.plan(List.of(
                        cand("phome 下界的", 0, 0, "the_nether", 100),
                        cand("phome 主世界的", 0, 0, "minecraft:overworld", 800)),
                List.of(), 100000, 100000, Double.NaN, "overworld", 4000, false);
        assertEquals("phome 主世界的", plan.teleport().command());
    }

    @Test
    @DisplayName("省不到 200 格不值得传送（原地传送白等 12s 也被这条天然覆盖）")
    void minSavingGate() {
        // 只省 100 格 → 不传
        assertNull(TownTransitPlanner.plan(List.of(cand("phome 近点", 0, 0, "overworld", 3900)),
                List.of(), 100000, 100000, Double.NaN, "overworld", 4000, false).teleport());
        // 省 300 格 → 传
        assertEquals("phome 有效点",
                TownTransitPlanner.plan(List.of(cand("phome 有效点", 0, 0, "overworld", 3700)),
                        List.of(), 100000, 100000, Double.NaN, "overworld", 4000, false).teleport().command());
        // 玩家就站在点上（省 0 格）→ 绝不传送
        assertNull(TownTransitPlanner.plan(List.of(cand("phome 脚下的点", 0, 0, "overworld", 60000)),
                List.of(), 100000, 100000, Double.NaN, "overworld", 60000, false).teleport());
    }

    @Test
    @DisplayName("bot 坐标只作信息量：只认 online 且 idle 的，最近的那个进 Plan")
    void botInfoOnlyEligible() {
        List<TownPoints.BotInfo> bots = List.of(
                new TownPoints.BotInfo("bot1", "OlelaNK", true, "idle", 100.0, 64.0, 100.0),
                new TownPoints.BotInfo("bot2", "OlelaNK2", true, "locked", 0.0, 64.0, 0.0),
                new TownPoints.BotInfo("bot3", "OlelaNK3", false, "idle", 1.0, 64.0, 1.0),
                new TownPoints.BotInfo("bot4", "OlelaNK4", true, "idle", 900.0, 64.0, 0.0));
        var plan = TownTransitPlanner.plan(List.of(), bots, 0, 0, Double.NaN,
                "overworld", 100000, false);
        assertEquals("bot1/OlelaNK", plan.nearestBotLabel());
        assertEquals(141.4, plan.nearestBotDist(), 0.5);
        assertNull(plan.teleport(), "bot 坐标当前只作信息量，不产生传送动作");
        assertTrue(plan.directDist() >= TownTransitPlanner.MIN_DIRECT_DIST);
    }

    // ── ③ 跨维度（2026-09-24 用户口径：小镇在目标维度有点位就先传过去）──────────

    @Test
    @DisplayName("跨维度：取目标维度里离目标最近的；跨维度不看 1500 门槛")
    void crossDimensionPicksNearestInTargetDim() {
        var plan = TownTransitPlanner.plan(List.of(
                        cand("phome 主世界近点", 0, 0, "overworld", 5),        // 维度不对 → 不选
                        cand("phome 下界远点", 0, 0, "the_nether", 900),
                        cand("ts", 0, 0, "minecraft:the_nether", 120)),
                List.of(), 100, 100, Double.NaN, "the_nether", 4000, true);
        assertEquals("ts", plan.teleport().command());

        // 直达距离只有 20 格（远低于 1500）也照样强制传送 —— 跨维度没有「直达」可言
        var tiny = TownTransitPlanner.plan(List.of(cand("ts", 0, 0, "the_nether", 10)),
                List.of(), 0, 0, Double.NaN, "the_nether", 20, true);
        assertEquals("ts", tiny.teleport().command());

        // 没有目标维度的候选 → 不选（调用方中止并提示）
        var none = TownTransitPlanner.plan(List.of(cand("phome 主世界的", 0, 0, "overworld", 3)),
                List.of(), 0, 0, Double.NaN, "the_nether", 20, true);
        assertNull(none.teleport());
    }

    @Test
    @DisplayName("跨维度可用性探测：hasCandidateInDimension 只看维度有无（家里/小镇点位都算）")
    void hasCandidateInDimensionSeesCloudAndHomes() {
        TownPoints.setDetectedTown("椰汁橙");
        TownPoints.applyCloud(
                List.of("椰汁橙", "潮汐亭"),
                List.of(
                        new TownPoints.CloudPoint("nk12:ts:2", "椰汁橙", "nk12", "ts", "", 1, 64, 2, "overworld"),
                        new TownPoints.CloudPoint("nk12:phome:14", "椰汁橙珍珠炮", "nk12", "phome", "珍珠炮",
                                3, 64, 4, "the_nether")),
                List.of());
        assertTrue(TownTransitPlanner.hasCandidateInDimension("the_nether"));
        assertTrue(TownTransitPlanner.hasCandidateInDimension("minecraft:overworld"));
        assertFalse(TownTransitPlanner.hasCandidateInDimension("the_end"));

        // candidatesFromState 的 toTarget 必须含落差：点 (1,64,2)、目标 (1.5,200,2.5)
        // → sqrt(水平 0.707² + 落差 136²)
        var cs = TownTransitPlanner.candidatesFromState(0, 0, 1.5, 2.5, 200.0);
        var nz = cs.stream().filter(c -> c.label().contains("椰汁橙") && c.dimension().equals("overworld"))
                .findFirst().orElseThrow();
        assertEquals(Math.sqrt(0.5 + 136.0 * 136.0), nz.toTarget(), 1e-6);

        // 清理静态状态，别影响别的用例
        TownPoints.clearSession();
        TownPoints.setDetectedTown("");
    }

    // ── ③ group 过滤：组内名字只对本组账号有效 ───────────────────────────────

    /**
     * 2026-09-24 曾有相反的判断（「group 只是哪个 bot 在管、/phome 全服通用」）并放开过跨组候选，
     * 被两条证据推翻，现已回退：
     * <ul>
     *   <li>{@code nk34:phome:1 (禁止删除)主城} 只有 nk34 组的 bot3 能用（58 次成功、落点与
     *       recordedPosition 逐位相同），nk12 组的 bot1 敲同名得到 {@code [TSL] 未找到PHome}
     *       （仓库 CHANGELOG.md:2409 就是这条暴露出来的）；</li>
     *   <li>205 份 bot 运行日志里跨组使用 <b>0 次</b>（bot1/bot2 只用 nk12 名字、bot3/bot4 只用 nk34 名字）。</li>
     * </ul>
     * 所以别组的 phome 是**传不过去的幽灵点**（选中 → 白等 5s → 跨维度还会整趟中止）。
     */
    @Test
    @DisplayName("组过滤：只收自己小镇那一组的点位；别组 phome 绝不进候选")
    void candidatesAreScopedToOwnGroup() {
        TownPoints.setDetectedTown("椰汁橙");
        TownPoints.applyCloud(
                List.of("椰汁橙", "潮汐亭"),
                List.of(
                        new TownPoints.CloudPoint("nk12:ts:2", "椰汁橙", "nk12", "ts", "", -22439, 72, -25580, "overworld"),
                        new TownPoints.CloudPoint("nk12:phome:9", "潮汐亭", "nk12", "phome", "(禁止删除)潮汐亭基地",
                                5847, 130, 28167, "overworld"),
                        // 别组（nk34）：坐标更近，但玩家的账号敲不动
                        new TownPoints.CloudPoint("nk34:phome:18", "(禁止删除)cxt建筑区", "nk34", "phome",
                                "(禁止删除)cxt建筑区", 5848, 130, 28170, "overworld"),
                        new TownPoints.CloudPoint("nk34:ts:3", "潮汐亭", "nk34", "ts", "", 5847, 130, 28170, "overworld")),
                List.of());
        double tx = 5848.5, tz = 28170.5;
        var cs = TownTransitPlanner.candidatesFromState(0, 0, tx, tz, 130.0);

        // 2026-09-25 起，别组的 phome 会以**中继候选**（relay:<pointKey> 前缀）进列表 ——
        // 玩家自己敲不动它，但可以请服务端派那一组的 bot 去敲再把玩家拉过来（接力传送）。
        // 所以这里的判据变成：**不能出现「别组的直连命令」**，别组只能走 relay: 前缀。
        assertFalse(cs.stream().anyMatch(c -> c.command().contains("cxt建筑区")
                        && !c.command().startsWith(TownTransitPlanner.RELAY_PREFIX)),
                "别组（nk34）的 phome 不能作为**直连**候选 —— 组内名字只对本组账号有效");
        assertTrue(cs.stream().anyMatch(c -> c.command().equals(
                        TownTransitPlanner.RELAY_PREFIX + "nk34:phome:18")),
                "别组的 phome 要以中继候选出现（那条路才走得通）");
        assertFalse(cs.stream().anyMatch(c -> c.command().equals("ts") && c.label().contains("潮汐亭")
                        && !c.label().contains("椰汁橙")),
                "别组的 ts 不能进候选（/ts 传的是敲的人自己小镇的点，语义对不上中继）");
        assertFalse(cs.stream().anyMatch(c -> c.command().startsWith(TownTransitPlanner.RELAY_PREFIX + "nk34:ts")),
                "别组的 ts 也不该做成中继候选");
        assertTrue(cs.stream().anyMatch(c -> c.command().equals("ts")), "自己那组的 ts 要进候选");
        assertTrue(cs.stream().anyMatch(c -> c.command().equals("phome (禁止删除)潮汐亭基地")),
                "自己那组的 phome 要进候选");

        // 离目标最近的**直连**可执行点 = 自己组的「(禁止删除)潮汐亭基地」(4.1 格)。
        // 不过别组那条更近（2.x 格）会以中继胜出 —— 这正是「接力传送」要的效果，见下一条用例。
        var plan = TownTransitPlanner.plan(cs, List.of(), tx, tz, 130.0, "overworld", 9999, false);
        assertEquals(TownTransitPlanner.RELAY_PREFIX + "nk34:phome:18", plan.teleport().command(),
                "更近的别组点应当以中继胜出");

        // 别组独有的维度不算「有可用传送点」——否则跨维度会放行然后当场中止
        TownPoints.applyCloud(List.of("椰汁橙", "潮汐亭"), List.of(
                new TownPoints.CloudPoint("nk12:ts:2", "椰汁橙", "nk12", "ts", "", 1, 64, 2, "overworld"),
                new TownPoints.CloudPoint("nk34:phome:22", "(禁止删除)刷沙机收集", "nk34", "phome",
                        "(禁止删除)刷沙机收集", 154, 12, 17, "the_end", true)), List.of());
        // 2026-09-25 起结论反过来了：别组的点虽然玩家自己敲不动，但**可以派那一组的 bot 去敲**
        // 再 /tpahere 把玩家拉过去（接力传送）—— 所以末地这类「只有别组有点」的维度现在是可达的。
        // 这是接力功能顺带打开的能力：以前跨末地会被判「没有该维度的传送点」直接中止。
        assertTrue(TownTransitPlanner.hasCandidateInDimension("the_end", 154, 17),
                "目标靠近封闭点时仍可中继直达后步行");
        assertFalse(TownTransitPlanner.hasCandidateInDimension("the_end", 355, 17),
                "远距离目标不能用封闭点作为跨维度起飞中转");

        TownPoints.clearSession();
        TownPoints.setDetectedTown("");
    }

    @Test
    @DisplayName("中继只在「真的更近」时胜出；自己组有更近的点时仍走直连")
    void relayOnlyWinsWhenActuallyCloser() {
        TownPoints.setDetectedTown("椰汁橙");
        TownPoints.applyCloud(List.of("椰汁橙", "潮汐亭"), List.of(
                // 自己组：离目标 10 格
                new TownPoints.CloudPoint("nk12:phome:9", "潮汐亭", "nk12", "phome", "(禁止删除)潮汐亭基地",
                        5848, 130, 28180, "overworld"),
                // 别组：离目标 3000 格（远得多）
                new TownPoints.CloudPoint("nk34:phome:18", "(禁止删除)cxt建筑区", "nk34", "phome",
                        "(禁止删除)cxt建筑区", 27837, 73, 3606, "overworld")),
                List.of());
        var plan = TownTransitPlanner.plan(
                TownTransitPlanner.candidatesFromState(0, 0, 5848.5, 28170.5, 130.0),
                List.of(), 5848.5, 28170.5, 130.0, "overworld", 999999, false);
        assertEquals("phome (禁止删除)潮汐亭基地", plan.teleport().command(),
                "别组点远得多时不该让中继抢单");
        TownPoints.clearSession();
        TownPoints.setDetectedTown("");
    }

    @Test
    @DisplayName("hasCandidateInDimension 与 plan() 同口径：本场拉黑的点不算「可用」")
    void hasCandidateInDimensionHonoursBlacklist() {
        TownPoints.setDetectedTown("椰汁橙");
        TownPoints.applyCloud(List.of("椰汁橙"), List.of(
                new TownPoints.CloudPoint("nk12:phome:14", "椰汁橙珍珠炮", "nk12", "phome", "椰汁橙珍珠炮",
                        3, 64, 4, "the_nether")), List.of());
        assertTrue(TownTransitPlanner.hasCandidateInDimension("the_nether"));
        TownPoints.markTeleportDead("phome 椰汁橙珍珠炮");
        try {
            // 不然就是「界面放行 → 立刻中止」的自相矛盾（用户白丢一单）
            assertFalse(TownTransitPlanner.hasCandidateInDimension("the_nether"));
            assertNull(TownTransitPlanner.plan(
                    List.of(cand("phome 椰汁橙珍珠炮", 0, 0, "the_nether", 10)),
                    List.of(), 0, 0, Double.NaN, "the_nether", 20, true).teleport());
        } finally {
            TownPoints.clearSession();
            TownPoints.setDetectedTown("");
        }
    }

    @Test
    @DisplayName("本场拉黑的传送点不再被选中（传送命令没生效 → 后续比对跳过它）")
    void deadTeleportsAreSkipped() {
        var near = cand("phome 潮汐亭基地", 5847, 130, 28167, "overworld", 4, 999);
        var far = cand("phome 远的", 0, 0, "overworld", 300);
        assertEquals("phome 潮汐亭基地", TownTransitPlanner.plan(List.of(near, far), List.of(),
                5848.5, 28170.5, 130.0, "overworld", 9999, false).teleport().command());

        TownPoints.markTeleportDead("phome 潮汐亭基地");
        try {
            assertEquals("phome 远的", TownTransitPlanner.plan(List.of(near, far), List.of(),
                    5848.5, 28170.5, 130.0, "overworld", 9999, false).teleport().command(),
                    "拉黑的那个点必须被跳过，改选次优");
            // 跨维度分支同样要跳过
            TownPoints.markTeleportDead("ts");
            assertNull(TownTransitPlanner.plan(List.of(cand("ts", 0, 0, "the_nether", 10)), List.of(),
                    0, 0, Double.NaN, "the_nether", 20, true).teleport());
        } finally {
            TownPoints.clearSession(); // 黑名单是会话态，clearSession 一并清掉
        }
        assertEquals("phome 潮汐亭基地", TownTransitPlanner.plan(List.of(near, far), List.of(),
                5848.5, 28170.5, 130.0, "overworld", 9999, false).teleport().command(),
                "退出服务器后黑名单清空，点位重新可用");
    }
}
