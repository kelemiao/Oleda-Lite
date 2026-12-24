package cn.oleda.find.localflight;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Default flight parameters with optional server-provided configuration.
 * Lite (2026-12-21): the built-in profile is the live server profile the r27 clients fly with,
 * baked in so that offline flight feels the same as the verified one. A validated server
 * configuration still replaces it for the duration of the session.
 * Missing or invalid server fields use the same built-in defaults.
 * Speeds use blocks/tick, durations use ms, angles use radians unless named Deg.
 * Published parameter objects are read-only for consumers.
 */
public final class FlightParams {
    /** 下界基准巡航高度。 */
    public double cruiseYNether = 400;
    /** 主世界基准巡航高度。 */
    public double cruiseYOverworld = 650;
    /** 末地基准巡航高度。 */
    public double cruiseYEnd = 400;
    /** 巡航基准俯仰角。 */
    public double cruisePitchRad = -0.08726646259971647;  // Lite: 线上 r27 参数
    /** 巡航高度带半宽（格）。5=原有锁高度；更大值允许在带内俯冲/爬升换速度。 */
    public double cruiseBandBlocks = 30;  // Lite: 线上 r27 参数
    /** 水平速度低于该值时启用速度自适应俯冲（m/s）；0=关闭。 */
    public double cruiseDiveBelowMps = 250;  // Lite: 线上 r27 参数
    /** 速度自适应俯冲角（度，正=低头）；0=关闭。 */
    public double cruiseDivePitchDeg = 12;  // Lite: 线上 r27 参数
    /** 由巡航转入逼近阶段的距离。 */
    public double approachRadius = 30;  // Lite: 线上 r27 参数
    /** 烟花路线末段减速范围。 */
    public double slowdownDist = 60;  // Lite: 线上 r27 参数
    /** 接近目标时停止烟花助推的距离。 */
    public double nearDisableDist = 45;
    /** 精细逼近完成半径。 */
    public double arriveRadius = 3.0;
    /** 常规激流固定蓄力时长。 */
    public double riptideHoldMs = 550;  // Lite: 线上 r27 参数
    /** 三叉戟垂直起飞蓄力时长。 */
    public double takeoffHoldMs = 550;
    /** 起飞上升接近目标高度时停止起新踢的剩余高度（格）；余量由已有向上动量滑行。 */
    public double ascentStopMarginBlocks = 200.0;
    /** 激流重新启用时的间隔计时参数。 */
    public double riptideGapMs = 0;
    /** 巡航基础激流循环间隔。 */
    public double cruiseKickIntervalMs = 800;  // Lite: 线上 r27 参数
    /** 释放后保留服务器冲量的滑行窗口。 */
    public double kickCoastMs = 250;  // Lite: 线上 r27 参数
    /** 中断接替时的水平保底速度。 */
    public double cruiseCoastFloor = 0.0;
    /** 近场减速斜率。 */
    public double cruiseDirectSlope = 0.2;  // Lite: 线上 r27 参数
    /** 首次重触发暂停的基础间隔倍数。 */
    public int reArmFirstPauseIntervals = 1;
    /** 速度塌陷判定阈值。 */
    public double collapseMps = 40;  // Lite: 线上 r27 参数
    /** 低速持续多久后判定塌陷。 */
    public double collapseMs = 400;  // Lite: 线上 r27 参数
    /** 单次中断接替允许持续的最长时间。 */
    public double relayMaxEpisodeMs = 240000;  // Lite: 线上 r27 参数
    /** 首次开始起飞蓄力时的俯仰角。 */
    public double launchPitchDeg = -75;  // Lite: 线上 r27 参数
    /** 巡航随机激流间隔的最小值。 */
    public double kickJitterMinMs = 970;  // Lite: 线上 r27 参数
    /** 巡航随机激流间隔的最大值。 */
    public double kickJitterMaxMs = 1070;  // Lite: 线上 r27 参数
    /** 巡航随机蓄力时间的最小值。 */
    public double kickHoldJitterMinMs = 700;  // Lite: 线上 r27 参数
    /** 巡航随机蓄力时间的最大值。 */
    public double kickHoldJitterMaxMs = 800;  // Lite: 线上 r27 参数
    /** 巡航再次显示视觉蓄力前的等待时间。 */
    public double kickVisualSuppressMs = 2000;  // Lite: 线上 r27 参数
    /** 巡航视角随机偏移幅度。 */
    public double kickLookJitterDeg = 1.5;  // Lite: 线上 r27 参数
    /** 巡航蓄力及释放时的俯仰角。 */
    public double kickReleasePitchDeg = -2;  // Lite: 线上 r27 参数
    /** 跟随实际冲量的动态水平补速目标上限；零关闭补速。 */
    public double cruiseAssistTarget = 0.0;
    /** 闩锁补速每 tick 最大速度增量。 */
    public double cruiseAssistRate = 0.0;
    /** 动态辅助目标比服务器速度低的余量。 */
    public double cruiseAssistQuoteUnder = 0.5;  // Lite: 线上 r27 参数
    /** 服务器速度跟随目标的最低值。 */
    public double cruiseAssistQuoteMin = 0.0;
    /** 补速触发的速度迟滞宽度。 */
    public double cruiseAssistGap = 1;  // Lite: 线上 r27 参数
    /** 一般距离下的烟花使用间隔。 */
    public double fireworkIntervalMs = 15000;  // Lite: 线上 r27 参数
    /** 远距离下的烟花使用间隔。 */
    public double fireworkIntervalFastMs = 5000;  // Lite: 线上 r27 参数
    /** 启用远距离烟花间隔的距离阈值。 */
    public double fireworkFastDist = 150;
    /** 烟花路线末段水平速度上限。 */
    public double approachSpeed = 0.4;  // Lite: 线上 r27 参数
    /** 烟花末段随距离减速的斜率。 */
    public double approachSlopePerBlock = 0.0067;  // Lite: 线上 r27 参数
    /** 精细逼近的距离比例系数。 */
    public double fineGain = 0.3;  // Lite: 线上 r27 参数
    /** 精细逼近时的速度上限。 */
    public double fineMaxSpeed = 3.6;  // Lite: 线上 r27 参数
    /** 垂直降落中水平校准速度上限。 */
    public double descendXzMax = 0.25;
    /** 降落中水平偏差修正比例。 */
    public double descendXzGain = 0.35;  // Lite: 线上 r27 参数
    /** 远离地面时请求的快速下降速度。 */
    public double descendFastSpeed = 18;  // Lite: 线上 r27 参数
    /** 接近地面时请求的中速下降速度。 */
    public double descendMidSpeed = 5;  // Lite: 线上 r27 参数
    /** 贴近地面时请求的慢速下降速度。 */
    public double descendSlowSpeed = 0.5;
    /** 使用快速下降档的剩余高度阈值。 */
    public double descendFastThreshold = 6;  // Lite: 线上 r27 参数
    /** 使用中速下降档的剩余高度阈值。 */
    public double descendMidThreshold = 2;
    /** 激流巡航高度修正的垂直速度增量。 */
    public double upRateRiptide = 0.35;  // Lite: 线上 r27 参数
    /** 烟花巡航高度修正的垂直速度增量。 */
    public double upRateFirework = 0.1;  // Lite: 线上 r27 参数
    /** 非激流上升阶段的垂直速度增量。 */
    public double ascendUpRate = 1.2;  // Lite: 线上 r27 参数
    /** 非激流上升末段的垂直速度增量。 */
    public double ascendUpRateSlow = 0.4;  // Lite: 线上 r27 参数
    /** 距巡航高度多近时切换慢速上升。 */
    public double ascendSlowdownRemaining = 100;  // Lite: 线上 r27 参数
    /** 巡航与部分对准阶段的垂直速度绝对值上限。 */
    public double verticalCap = 4;  // Lite: 线上 r27 参数
    /** 起飞前允许的水平偏差。 */
    public double alignTolerance = 0.05;
    /** 起飞前水平对准速度上限参数。 */
    public double alignMaxSpeed = 0.14;  // Lite: 线上 r27 参数
    /** 起飞对准后要求稳定的 tick 数。 */
    public int alignStableTicks = 3;  // Lite: 线上 r27 参数
    /** 巡航额外水平加速的最大tick占比，单位百分比；动态补速与中断保底共用预算。 */
    public double maxCruiseOverridePercent = 0;  // Lite: 线上 r27 参数

    private static final FlightParams DEFAULTS = new FlightParams();
    private static volatile FlightParams active = DEFAULTS;
    private static volatile boolean serverOverridesActive;
    private FlightParams() {}

    public static FlightParams current() {
        return active;
    }
    /** Optional per-server profile; null selects the complete local profile. */
    public static void applyServerParameters(FlightParams params) {
        active = params == null ? DEFAULTS : params;
        serverOverridesActive = params != null;
    }
    public static FlightParams defaults() { return DEFAULTS; }
    public static String sourceTag() { return serverOverridesActive ? "服务器可选配置" : "内置飞行配置"; }
    public static void clearServerParameters() { applyServerParameters(null); }

    public static FlightParams fromJson(JsonObject o) {
        if (o == null) return null;
        FlightParams p = new FlightParams();
        p.cruiseYNether = num(o, "cruiseYNether", p.cruiseYNether);
        p.cruiseYOverworld = num(o, "cruiseYOverworld", p.cruiseYOverworld);
        p.cruiseYEnd = num(o, "cruiseYEnd", p.cruiseYEnd);
        p.cruisePitchRad = num(o, "cruisePitchRad", p.cruisePitchRad);
        p.cruiseBandBlocks = num(o, "cruiseBandBlocks", p.cruiseBandBlocks);
        p.cruiseDiveBelowMps = num(o, "cruiseDiveBelowMps", p.cruiseDiveBelowMps);
        p.cruiseDivePitchDeg = num(o, "cruiseDivePitchDeg", p.cruiseDivePitchDeg);
        p.approachRadius = num(o, "approachRadius", p.approachRadius);
        p.slowdownDist = num(o, "slowdownDist", p.slowdownDist);
        p.nearDisableDist = num(o, "nearDisableDist", p.nearDisableDist);
        p.arriveRadius = num(o, "arriveRadius", p.arriveRadius);
        p.riptideHoldMs = num(o, "riptideHoldMs", p.riptideHoldMs);
        p.takeoffHoldMs = num(o, "takeoffHoldMs", p.takeoffHoldMs);
        p.ascentStopMarginBlocks = num(o, "ascentStopMarginBlocks", p.ascentStopMarginBlocks);
        p.riptideGapMs = num(o, "riptideGapMs", p.riptideGapMs);
        p.cruiseKickIntervalMs = num(o, "cruiseKickIntervalMs", p.cruiseKickIntervalMs);
        p.kickCoastMs = num(o, "kickCoastMs", p.kickCoastMs);
        p.cruiseCoastFloor = num(o, "cruiseCoastFloor", p.cruiseCoastFloor);
        p.cruiseDirectSlope = num(o, "cruiseDirectSlope", p.cruiseDirectSlope);
        p.reArmFirstPauseIntervals = (int) num(o, "reArmFirstPauseIntervals", p.reArmFirstPauseIntervals);
        p.collapseMps = num(o, "collapseMps", p.collapseMps);
        p.collapseMs = num(o, "collapseMs", p.collapseMs);
        p.relayMaxEpisodeMs = num(o, "relayMaxEpisodeMs", p.relayMaxEpisodeMs);
        p.launchPitchDeg = num(o, "launchPitchDeg", p.launchPitchDeg);
        p.kickJitterMinMs = num(o, "kickJitterMinMs", p.kickJitterMinMs);
        p.kickJitterMaxMs = num(o, "kickJitterMaxMs", p.kickJitterMaxMs);
        p.kickHoldJitterMinMs = num(o, "kickHoldJitterMinMs", p.kickHoldJitterMinMs);
        p.kickHoldJitterMaxMs = num(o, "kickHoldJitterMaxMs", p.kickHoldJitterMaxMs);
        p.kickVisualSuppressMs = num(o, "kickVisualSuppressMs", p.kickVisualSuppressMs);
        p.kickLookJitterDeg = num(o, "kickLookJitterDeg", p.kickLookJitterDeg);
        p.kickReleasePitchDeg = num(o, "kickReleasePitchDeg", p.kickReleasePitchDeg);
        p.cruiseAssistTarget = num(o, "cruiseAssistTarget", p.cruiseAssistTarget);
        p.cruiseAssistRate = num(o, "cruiseAssistRate", p.cruiseAssistRate);
        p.cruiseAssistQuoteUnder = num(o, "cruiseAssistQuoteUnder", p.cruiseAssistQuoteUnder);
        p.cruiseAssistQuoteMin = num(o, "cruiseAssistQuoteMin", p.cruiseAssistQuoteMin);
        p.cruiseAssistGap = num(o, "cruiseAssistGap", p.cruiseAssistGap);
        p.fireworkIntervalMs = num(o, "fireworkIntervalMs", p.fireworkIntervalMs);
        p.fireworkIntervalFastMs = num(o, "fireworkIntervalFastMs", p.fireworkIntervalFastMs);
        p.fireworkFastDist = num(o, "fireworkFastDist", p.fireworkFastDist);
        p.approachSpeed = num(o, "approachSpeed", p.approachSpeed);
        p.approachSlopePerBlock = num(o, "approachSlopePerBlock", p.approachSlopePerBlock);
        p.fineGain = num(o, "fineGain", p.fineGain);
        p.fineMaxSpeed = num(o, "fineMaxSpeed", p.fineMaxSpeed);
        p.descendXzMax = num(o, "descendXzMax", p.descendXzMax);
        p.descendXzGain = num(o, "descendXzGain", p.descendXzGain);
        p.descendFastSpeed = num(o, "descendFastSpeed", p.descendFastSpeed);
        p.descendMidSpeed = num(o, "descendMidSpeed", p.descendMidSpeed);
        p.descendSlowSpeed = num(o, "descendSlowSpeed", p.descendSlowSpeed);
        p.descendFastThreshold = num(o, "descendFastThreshold", p.descendFastThreshold);
        p.descendMidThreshold = num(o, "descendMidThreshold", p.descendMidThreshold);
        p.upRateRiptide = num(o, "upRateRiptide", p.upRateRiptide);
        p.upRateFirework = num(o, "upRateFirework", p.upRateFirework);
        p.ascendUpRate = num(o, "ascendUpRate", p.ascendUpRate);
        p.ascendUpRateSlow = num(o, "ascendUpRateSlow", p.ascendUpRateSlow);
        p.ascendSlowdownRemaining = num(o, "ascendSlowdownRemaining", p.ascendSlowdownRemaining);
        p.verticalCap = num(o, "verticalCap", p.verticalCap);
        p.alignTolerance = num(o, "alignTolerance", p.alignTolerance);
        p.alignMaxSpeed = num(o, "alignMaxSpeed", p.alignMaxSpeed);
        p.alignStableTicks = (int) num(o, "alignStableTicks", p.alignStableTicks);
        p.maxCruiseOverridePercent = num(o, "maxCruiseOverridePercent", p.maxCruiseOverridePercent);
        p.sanitize();
        return p;
    }

    public void sanitize() {
        cruiseYNether = clamp(cruiseYNether, 32, 1000);
        cruiseYOverworld = clamp(cruiseYOverworld, 32, 1000);
        cruiseYEnd = clamp(cruiseYEnd, 32, 1000);
        cruisePitchRad = clamp(cruisePitchRad, -0.6, 0.1);
        cruiseBandBlocks = clamp(cruiseBandBlocks, 5.0, 200.0);
        cruiseDiveBelowMps = clamp(cruiseDiveBelowMps, 0.0, 400.0);
        cruiseDivePitchDeg = clamp(cruiseDivePitchDeg, 0.0, 30.0);
        approachRadius = clamp(approachRadius, 8, 200);
        slowdownDist = clamp(slowdownDist, 8, 500);
        nearDisableDist = clamp(nearDisableDist, 0, 400);
        arriveRadius = clamp(arriveRadius, 1, 20);
        riptideHoldMs = clamp(riptideHoldMs, 500, 2000);
        takeoffHoldMs = clamp(takeoffHoldMs, 550, 2000);
        ascentStopMarginBlocks = clamp(ascentStopMarginBlocks, 0, 400);
        riptideGapMs = clamp(riptideGapMs, 0, 1000);
        cruiseKickIntervalMs = clamp(cruiseKickIntervalMs, 300, 30000);
        kickCoastMs = clamp(kickCoastMs, 0, 1500);
        cruiseCoastFloor = clamp(cruiseCoastFloor, 0.0, 20.0);
        cruiseDirectSlope = clamp(cruiseDirectSlope, 0.02, 0.5);
        reArmFirstPauseIntervals = Math.max(1, Math.min(4, reArmFirstPauseIntervals));
        collapseMps = clamp(collapseMps, 0.0, 150.0);
        collapseMs = clamp(collapseMs, 200, 3000);
        relayMaxEpisodeMs = clamp(relayMaxEpisodeMs, 30000, 600000);
        launchPitchDeg = clamp(launchPitchDeg, -89.0, -30.0);
        kickJitterMinMs = clamp(kickJitterMinMs, 0, 2000);
        kickJitterMaxMs = clamp(kickJitterMaxMs, 0, 2000);
        kickHoldJitterMinMs = clamp(kickHoldJitterMinMs, 0, 1500);
        kickHoldJitterMaxMs = clamp(kickHoldJitterMaxMs, 0, 1500);
        kickVisualSuppressMs = clamp(kickVisualSuppressMs, 0, 10000);
        kickLookJitterDeg = clamp(kickLookJitterDeg, 0, 8.0);
        kickReleasePitchDeg = clamp(kickReleasePitchDeg, -30, 15);
        cruiseAssistTarget = clamp(cruiseAssistTarget, 0, 20.0);
        cruiseAssistRate = clamp(cruiseAssistRate, 0, 20.0);
        cruiseAssistQuoteUnder = clamp(cruiseAssistQuoteUnder, 0, 3.0);
        cruiseAssistQuoteMin = clamp(cruiseAssistQuoteMin, 0, 20.0);
        cruiseAssistGap = clamp(cruiseAssistGap, 0, 6.0);
        fireworkIntervalMs = clamp(fireworkIntervalMs, 2000, 60000);
        fireworkIntervalFastMs = clamp(fireworkIntervalFastMs, 1000, 30000);
        fireworkFastDist = clamp(fireworkFastDist, 0, 2000);
        approachSpeed = clamp(approachSpeed, 0.05, 2.0);
        approachSlopePerBlock = clamp(approachSlopePerBlock, 0.0005, 0.05);
        fineGain = clamp(fineGain, 0.05, 1.0);
        fineMaxSpeed = clamp(fineMaxSpeed, 0.4, 8.0);
        descendXzMax = clamp(descendXzMax, 0.05, 1.0);
        descendXzGain = clamp(descendXzGain, 0.02, 0.6);
        descendFastSpeed = clamp(descendFastSpeed, 2.0, 30.0);
        descendMidSpeed = clamp(descendMidSpeed, 0.5, 10.0);
        descendSlowSpeed = clamp(descendSlowSpeed, 0.1, 3.0);
        descendFastThreshold = clamp(descendFastThreshold, 2, 30);
        descendMidThreshold = clamp(descendMidThreshold, 0.5, 10);
        upRateRiptide = clamp(upRateRiptide, 0.05, 1.0);
        upRateFirework = clamp(upRateFirework, 0.02, 0.5);
        ascendUpRate = clamp(ascendUpRate, 0.1, 3.0);
        ascendUpRateSlow = clamp(ascendUpRateSlow, 0.05, 1.0);
        ascendSlowdownRemaining = clamp(ascendSlowdownRemaining, 0, 1000);
        verticalCap = clamp(verticalCap, 1.0, 6.0);
        alignTolerance = clamp(alignTolerance, 0.01, 0.5);
        alignMaxSpeed = clamp(alignMaxSpeed, 0.01, 0.5);
        maxCruiseOverridePercent = clamp(maxCruiseOverridePercent, 0, 100);
        alignStableTicks = Math.max(1, Math.min(40, alignStableTicks));
        if (nearDisableDist >= slowdownDist) {
            nearDisableDist = Math.max(0, slowdownDist - 5);
        }
        if (descendMidThreshold >= descendFastThreshold) {
            descendMidThreshold = Math.max(0.5, descendFastThreshold - 1);
        }
    }


    private static double num(JsonObject o, String key, double defaultValue) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) {
            return defaultValue;
        }
        double v = e.getAsDouble();
        return Double.isFinite(v) ? v : defaultValue;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
