package cn.oleda.find.localflight;

import java.util.Random;

/**
 * 踢节拍/持握的人形抖动（1.3.17，2026-10-13 速度分析 P1，纯逻辑便于单测）。
 *
 * <p>背景：自动踢循环 801/850ms 恒定节拍 + 恒定 550ms 持握是「节拍器特征」，而手飞是
 * 800-1100ms 节拍 / ~650ms 持握的人形抖动——定制反作弊对完美节拍静默丢结算是常见手法，
 * 与实测「自动踢结算率 ~48% vs 手飞 ~90%」的差距兼容（docs/SPEED-ANALYSIS-20261013.md §3）。
 *
 * <p>启用判定集中在这里：区间非法（max&lt;=min、min 低于物理下限、全 0）一律视为关闭并
 * 返回 0，FlightController 拿到 0 就回退既有固定节拍，调用方不需要重复判。
 */
public final class KickJitter {

    /** 本周期踢间隔(ms)。未启用返回 0。物理下限 300（与 cruiseKickIntervalMs 的 clamp 同水位）。 */
    public static long intervalMs(FlightParams par, Random rng) {
        return draw(par.kickJitterMinMs, par.kickJitterMaxMs, 300, rng);
    }

    /** 本发持握时长(ms)。未启用返回 0。物理下限 500（服务端结算门 ≥10 tick=500ms）。 */
    public static long holdMs(FlightParams par, Random rng) {
        return draw(par.kickHoldJitterMinMs, par.kickHoldJitterMaxMs, 500, rng);
    }

    /** 视线人形抖动幅度(度,均匀 ±a)。未启用返回 0。 */
    public static double lookJitterDeg(FlightParams par, Random rng) {
        double a = par.kickLookJitterDeg;
        if (a <= 0) {
            return 0;
        }
        return (rng.nextDouble() * 2.0 - 1.0) * a;
    }

    /** 闭区间 [min,max] 均匀整数抽取；max<=min、min<floor 或 max<=0 返回 0（关闭）。 */
    static long draw(double min, double max, long floor, Random rng) {
        long lo = (long) min;
        long hi = (long) max;
        if (hi <= lo || lo < floor || hi <= 0) {
            return 0;
        }
        return lo + rng.nextLong(hi - lo + 1);
    }

    private KickJitter() {
    }
}
