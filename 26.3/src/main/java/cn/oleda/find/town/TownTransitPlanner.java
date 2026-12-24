package cn.oleda.find.town;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 飞行前「点位比对」（2026-09-24）——bot 快速三维移动「最开始那脚传送」的客户端版。
 *
 * <p>用户口径：执行传送相关（起飞飞远目标）时先做点位比对，候选包括
 * <b>① 玩家自己的 home 坐标</b>、<b>② 在线且空闲的 bot 的坐标</b>、
 * <b>③ 小镇的 phome / ts</b>（椰汁橙 / 潮汐亭用 bot 点位表 nk12 / nk34；其它小镇用
 * 云端+本地档案）。选一个先跳一脚，跳完接着飞剩下的（见 LocalFlightManager 的 PRE_TRANSIT 段）。
 *
 * <h2>挑哪一个：点位到目标的距离</h2>
 * 传送过去之后剩下的路就是「点位 → 目标」这一段，所以<b>它最短 = 整趟最快</b>：
 * 按 {@link Candidate#toTarget}（<b>三维距离，含落差</b>）从小到大取。
 * 基线是「不传送、直接飞」的 {@code directDist} —— 只有省得够多（{@link #MIN_SAVING}）
 * 才值得传一次。
 *
 * <h2>2026-09-24 用户抓出的选点 bug（已修）</h2>
 * 曾有一条 {@code MIN_HOP = 32} 的门槛，本意是「玩家已经站在这个点上 → 传送是空操作」，
 * 但代码里比的是 <b>点位到目标</b> 的距离 —— 于是「离目标 32 格以内」的点位（<b>正是最优解</b>）
 * 全被当成「脚下点」枪毙，<b>离目标越近越会被跳过</b>。
 * 实测（2026-09-24 21:44:58）：目标 <b>cxt多物品仓库</b> (5848.0,130,28170.0) ——
 * 同一张表里 {@code nk12:phome:9}（名字「潮汐亭」、命令 {@code /phome (禁止删除)潮汐亭基地}）
 * 就在 <b>4.1 格</b>外，却被 MIN_HOP 枪毙，改选了 <b>1127 格</b>外的 home，白飞 ~7s。
 * 现在该门槛<b>整条删除</b>：玩家站着不动导致的空操作，{@link #MIN_SAVING} 天然覆盖 ——
 * 「省下的距离」不可能超过「玩家到点位的距离」（三角不等式），省不到门槛就压根不传。
 *
 * <h2>「最近」的边界：只在<b>可执行</b>的点里最近</h2>
 * 别组的橙光点（例如目标旁 1.0 格的 {@code nk34:ts:3}）<b>不是候选</b>，因为组内的
 * `/phome` 名字 / `/ts` 只对本组账号有效（见 {@code candidatesFromState} 的长注释）。
 * 所以「绝对最近」的准确说法是：<b>在玩家这个小镇真正能敲出去的点里最近</b>。
 */
public final class TownTransitPlanner {

    /**
     * 一个可传送候选点（{@code command} 不带前导斜杠，直接喂
     * {@code ClientPacketListener#sendCommand}）。
     *
     * @param toTarget   <b>到目标的三维距离（含落差）</b>—— 排序与取舍的唯一依据
     * @param fromPlayer 到玩家的水平距离（仅日志/排查展示用）
     */
    public record Candidate(String command, String label,
                            double x, double y, double z, String dimension,
                            double toTarget, double fromPlayer, boolean walkOnly, String pointKey) {
        public Candidate(String command, String label, double x, double y, double z, String dimension,
                         double toTarget, double fromPlayer) {
            this(command, label, x, y, z, dimension, toTarget, fromPlayer, false, "");
        }

        public Candidate(String command, String label, double x, double y, double z, String dimension,
                         double toTarget, double fromPlayer, boolean walkOnly) {
            this(command, label, x, y, z, dimension, toTarget, fromPlayer, walkOnly, "");
        }

        Candidate asWalkOnly(boolean restricted) {
            return restricted ? new Candidate(command, label, x, y, z, dimension, toTarget, fromPlayer, true, pointKey) : this;
        }

        public Candidate withPointKey(String key) {
            return new Candidate(command, label, x, y, z, dimension, toTarget, fromPlayer, walkOnly,
                    key == null ? "" : key);
        }
    }

    public static boolean withinWalkingTransitRange(double x, double z, double targetX, double targetZ) {
        return Math.hypot(x - targetX, z - targetZ) <= 200.0;
    }

    private static boolean usableForTarget(Candidate c, double x, double z) {
        return !c.walkOnly() || withinWalkingTransitRange(c.x(), c.z(), x, z);
    }

    /** 比对结果（teleport=null 表示不传送）。 */
    public record Plan(Candidate teleport, double directDist, double nearestBotDist,
                       String nearestBotLabel) {}

    /**
     * 「短途」的分界（格）。它**只用来选门槛**（见 {@link #MIN_SAVING_SHORT}），
     * 不再是一条「短途一律不传」的否决线 —— 那条地板是从 bot 端借来的（bot 一脚要等 12s），
     * 与本地 0.4~0.6s 的成本模型不符，会把「1400 格外、点位就在目标旁边」的最优解整条枪毙。
     */
    public static final double MIN_DIRECT_DIST = 1500.0;

    /** 直达 ≥{@link #MIN_DIRECT_DIST} 时，传送至少要省这么多格才值得（约 1s 巡航）。 */
    public static final double MIN_SAVING = 200.0;

    /**
     * 直达 &lt;{@link #MIN_DIRECT_DIST} 时的门槛（100 格 ≈ 0.36s 巡航）。
     *
     * <p>2026-09-26 用户口径:「不管是怎么下单的,都不能这样至少省 600,100 就行了」。
     * 原来是 600（≈2.4s 巡航）,理由是「近程省下的绝对值小,还要盖住落进仓库再走出去的风险」；
     * 但本地传送实测只要 0.4~0.6s（2026-09-24 七趟日志），600 格的门槛把大量
     * 「点位就在目标旁边」的近程最优解整条枪毙了 —— 那才是最常见的场景。
     * 降到 100:仍然盖得住一次 0.5s 的命令往返,又不会挡掉真正划算的那一脚。
     */
    public static final double MIN_SAVING_SHORT = 100.0;

    /**
     * 中继候选的命令前缀（2026-09-25）：{@code relay:<pointKey>}。
     *
     * <p>别组小镇的 phome 名字玩家**自己敲不动**（组内名字只对本组账号有效），
     * 但可以让那一组的 bot 去敲、再把玩家 {@code /tpahere} 拉过来 —— 这条就是「接力传送」。
     * 用前缀而不是给 Candidate 加字段：候选的构造点有 4 处，加字段要全线改；
     * 前缀只在 planPreTransit 一处消费，改动面最小。
     */
    public static final String RELAY_PREFIX = "relay:";

    /** 三维距离（含落差）；targetY 未知（NaN/null）时退化为水平距离。 */
    public static double cost(double cx, double cz, double targetX, double targetZ,
                              double pointY, Double targetY) {
        double dxz = Math.hypot(cx - targetX, cz - targetZ);
        // NaN 永不等于自己（`y == Double.NaN` 恒 false），必须用 isNaN
        if (targetY == null || Double.isNaN(targetY) || Double.isNaN(pointY)) return dxz;
        double dy = pointY - targetY;
        return Math.sqrt(dxz * dxz + dy * dy);
    }

    private TownTransitPlanner() {}

    /** 无指定 y 的便捷入口（候选的 toTarget 已按水平算好）。 */
    public static Plan plan(List<Candidate> candidates, List<TownPoints.BotInfo> bots,
                            String targetDim, double directDist) {
        return plan(candidates, bots, 0, 0, Double.NaN, targetDim, directDist, false);
    }

    /**
     * @param targetX,targetZ,targetY 目标位置（只用于算 bot 快照的「信息量距离」）
     * @param crossDimension true = 玩家当前不在目标维度（本地飞行跨不了维度）：此时没有
     *  「直达」基线可言，候选只认目标维度的、按<b>离目标最近</b>选，且**必须传送**
     *  （一个候选都没有 = 飞不了，调用方另行提示）。
     */
    public static Plan plan(List<Candidate> candidates, List<TownPoints.BotInfo> bots,
                            double targetX, double targetZ, double targetY, String targetDim,
                            double directDist, boolean crossDimension) {
        return plan(candidates, bots, targetX, targetZ, targetY, targetDim, directDist, crossDimension, false);
    }

    public static Plan plan(List<Candidate> candidates, List<TownPoints.BotInfo> bots,
                            double targetX, double targetZ, double targetY, String targetDim,
                            double directDist, boolean crossDimension, boolean escapingEnclosure) {
        String dim = normalizeDim(targetDim);
        Candidate best = null;
        double bestCost = 0;
        if (crossDimension) {
            for (Candidate c : candidates) {
                if (c == null || c.command() == null || c.command().isEmpty()) continue;
                if (TownPoints.isTeleportDead(c.command())) continue; // 本场传不动过的，别再选
                if (!normalizeDim(c.dimension()).equals(dim)) continue;
                if (!usableForTarget(c, targetX, targetZ)) continue;
                if (best == null || c.toTarget() < bestCost) {
                    best = c;
                    bestCost = c.toTarget();
                }
            }
        } else {
            // 门槛：省得够多才值得传一次。
            // **不再有「直达 ≥1500 格」这条地板** —— 它是从 bot 端借来的（bot 一脚传送要
            // 等 12s），本地传送实测只要 0.4~0.6s（2026-09-24 七趟日志），成本模型完全不同：
            // 本地的固定开销（装备/扫描/对准/起飞/降落 ≈ 6s）传不传都要付，传送唯一多出来的
            // 就是那 0.5s 命令往返 —— 所以「省得够多」一条门槛就够；地板只会把
            // 「1400 格外、点位就在目标旁边 3 格」这种最优解整条枪毙（复核已用真实构造坐实）。
            // 近程把门槛抬到 600 格：短途省下的绝对值本来就小，要盖住「落进仓库还得走出去」的风险。
            double need = directDist < MIN_DIRECT_DIST ? MIN_SAVING_SHORT : MIN_SAVING;
            for (Candidate c : candidates) {
                if (c == null || c.command() == null || c.command().isEmpty()) continue;
                if (TownPoints.isTeleportDead(c.command())) continue; // 本场传不动过的，别再选
                if (!normalizeDim(c.dimension()).equals(dim)) continue;
                // 只按「省得够多」过滤；**不再有 MIN_HOP**（它按点位→目标判「脚下」，见类注释）
                if (!usableForTarget(c, targetX, targetZ)) continue;
                if (!escapingEnclosure && !c.walkOnly() && directDist - c.toTarget() < need) continue;
                if (best == null || c.toTarget() < bestCost) {
                    best = c;
                    bestCost = c.toTarget();
                }
            }
        }
        double botBest = Double.MAX_VALUE;
        String botLabel = "";
        if (bots != null) {
            boolean hasY = !Double.isNaN(targetY);
            for (TownPoints.BotInfo b : bots) {
                if (b == null || !b.online() || !"idle".equals(b.status())
                        || b.x() == null || b.z() == null) continue;
                double d = hasY && b.y() != null
                        ? Math.hypot(Math.hypot(b.x() - targetX, b.z() - targetZ), b.y() - targetY)
                        : Math.hypot(b.x() - targetX, b.z() - targetZ);
                if (d < botBest) {
                    botBest = d;
                    botLabel = b.id() + "/" + b.name();
                }
            }
        }
        return new Plan(best, directDist, botBest, botLabel);
    }

    /**
     * 飞行中重新选点：当前位置的“直接起飞”视为玩家自身点，主动跳过；
     * 始终从真实可传送候选里选离目标最近的一个。
     */
    public static Plan planAirborne(List<Candidate> candidates, List<TownPoints.BotInfo> bots,
                                    double targetX, double targetZ, double targetY, String targetDim,
                                    double directDist, boolean crossDimension) {
        // escapingEnclosure=true 同时关闭“省得够多才值得传送”的普通地面门槛，
        // 因而这里永远只会落到一个真实候选，而不会把当前位置自身点当结果。
        return plan(candidates, bots, targetX, targetZ, targetY, targetDim,
                directDist, crossDimension, true);
    }

    /**
     * 按当前状态拼候选：自己的 home（本地档案）+ 小镇 phome/ts
     * （椰汁橙 → nk12、潮汐亭 → nk34 的 bot 点位；其它小镇 → 云端+本地档案）。
     *
     * @param playerX,playerZ 玩家当前位置（只用于 {@link Candidate#fromPlayer}）
     * @param targetX,targetZ,targetY 目标位置（决定 {@link Candidate#toTarget}；targetY 可为 NaN）
     */
    public static List<Candidate> candidatesFromState(double playerX, double playerZ,
                                                      double targetX, double targetZ, double targetY) {
        List<Candidate> out = new ArrayList<>();
        for (Map.Entry<String, TownPoints.Entry> e : TownPoints.homes().entrySet()) {
            TownPoints.Entry v = e.getValue();
            out.add(candidate("home", "home:" + e.getKey(), v.x(), v.y(), v.z(), v.dimension(),
                    playerX, playerZ, targetX, targetZ, targetY).asWalkOnly(TownPoints.isClosedHome(e.getKey())));
        }
        String town = TownPoints.town();
        boolean special = TownPoints.TOWN_NZ.equals(town) || TownPoints.TOWN_CXT.equals(town);
        // 橙光点位表（云端下发）。**组内的 `/phome` 名字只对本组账号有效** ——
        // 实证：`nk34:phome:1 (禁止删除)主城` 只有 nk34 组的 bot3 能用（58 次成功、落点与
        // recordedPosition 逐位相同），nk12 组的 bot1 敲同名得到 `[TSL] 未找到PHome: (禁止删除)主城`
        // （仓库 CHANGELOG.md:2409 就是这条暴露出来的）；205 份 bot 运行日志里跨组使用 0 次
        // （bot1/bot2 只用 nk12 名字、bot3/bot4 只用 nk34 名字）。所以**不能**把别组的 phome
        // 也塞进候选 —— 那会做成传不过去的幽灵点（白等 5s，跨维度还会整趟中止）。
        // 2026-09-24 曾按「group 是哪个 bot 在管、phome 全服通用」放开过一版，被上面两条证据推翻，已回退。
        String group = TownPoints.TOWN_NZ.equals(town) ? "nk12"
                : TownPoints.TOWN_CXT.equals(town) ? "nk34" : "";
        if (!group.isEmpty()) {
            for (TownPoints.CloudPoint c : TownPoints.botPoints()) {
                if (!group.equals(c.group())) continue;
                if ("ts".equals(c.method())) {
                    out.add(candidate("ts", "ts(" + c.name() + ")", c.x(), c.y(), c.z(), c.dimension(),
                            playerX, playerZ, targetX, targetZ, targetY).withPointKey(c.key()));
                } else if ("phome".equals(c.method()) && c.arg() != null && !c.arg().isBlank()) {
                    out.add(candidate("phome " + c.arg(), "phome:" + c.name(), c.x(), c.y(), c.z(), c.dimension(),
                            playerX, playerZ, targetX, targetZ, targetY).asWalkOnly(c.walkOnly()).withPointKey(c.key()));
                }
            }
        }
        // 别组小镇的 phome：玩家敲不动，但可以作为**中继候选**（派那一组的 bot 去敲）。
        // 只收 phome（phome 名对任何组都是显式名字，bot 敲自己那组的一定能中）；
        // `/ts` 不收 —— 它传的是「敲的那个人所在小镇」的传送点，对别组 bot 来说落点是它自己镇，
        // 不是这个点位记录的坐标，语义对不上。
        for (TownPoints.CloudPoint c : TownPoints.botPoints()) {
            if (group.equals(c.group())) continue;
            if (!"phome".equals(c.method()) || c.arg() == null || c.arg().isBlank()) continue;
            out.add(candidate(RELAY_PREFIX + c.key(), "中继:phome:" + c.name(),
                    c.x(), c.y(), c.z(), c.dimension(),
                    playerX, playerZ, targetX, targetZ, targetY).asWalkOnly(c.walkOnly()).withPointKey(c.key()));
        }

        if (!special && !town.isEmpty()) {
            TownPoints.TownRecord rec = TownPoints.archive().get(town);
            if (rec != null) {
                if (rec.ts() != null) {
                    out.add(candidate("ts", "ts(" + town + ")", rec.ts().x(), rec.ts().y(), rec.ts().z(),
                            rec.ts().dimension(), playerX, playerZ, targetX, targetZ, targetY));
                }
                for (Map.Entry<String, TownPoints.Entry> e : rec.phomes().entrySet()) {
                    TownPoints.Entry v = e.getValue();
                    if (!TownPoints.isClosedTownPoint("phome " + e.getKey())) {
                        out.add(candidate("phome " + e.getKey(), "phome:" + e.getKey(), v.x(), v.y(), v.z(),
                                v.dimension(), playerX, playerZ, targetX, targetZ, targetY));
                    }
                }
            }
        }
        return out;
    }

    /** 手上有没有**目标维度**可用的传送点（只看维度有无，距离无所谓）。 */
    public static boolean hasCandidateInDimension(String dim) {
        return hasCandidateInDimension(dim, Double.NaN, Double.NaN);
    }

    public static boolean hasCandidateInDimension(String dim, double targetX, double targetZ) {
        String want = normalizeDim(dim);
        for (Candidate c : candidatesFromState(0, 0, 0, 0, Double.NaN)) {
            // 与 plan() 同口径：本场拉黑过的点不算「可用」
            // —— 否则界面放行、plan() 返回 null，玩家会看到「点位传送已提交」紧跟着一句
            // 「没有该维度的传送点」而整趟中止（2026-09-24 复核抓出的自相矛盾）。
            if (TownPoints.isTeleportDead(c.command())) continue;
            if (normalizeDim(c.dimension()).equals(want) && usableForTarget(c, targetX, targetZ)) return true;
        }
        return false;
    }

    /** 拼一个候选：toTarget = 三维（含落差）到目标；fromPlayer = 水平到玩家。 */
    private static Candidate candidate(String command, String label, double x, double y, double z,
                                       String dim, double playerX, double playerZ,
                                       double targetX, double targetZ, double targetY) {
        double toTarget = Double.isNaN(targetY)
                ? Math.hypot(x - targetX, z - targetZ)
                : cost(x, z, targetX, targetZ, y, targetY);
        return new Candidate(command, label, x, y, z, dim, toTarget,
                Math.hypot(x - playerX, z - playerZ));
    }

    /** 维度串归一化（去 minecraft: 前缀、小写）。 */
    public static String normalizeDim(String dim) {
        String s = dim == null ? "" : dim.trim().toLowerCase(Locale.ROOT);
        return s.startsWith("minecraft:") ? s.substring("minecraft:".length()) : s;
    }
}
