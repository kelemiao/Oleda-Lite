package cn.oleda.find.localflight;

/**
 * 单笔订单全流程分段计时（2026-09-24 用户口径：「加入更详细时间戳的日志记录，检测单个订单
 * 全流程全部分区耗时」）。
 *
 * <p>从**下单那一刻**（遮罩开始渐显）起算，逐段打点：前传（点位比对+传送+等落地）→ 装备检查 →
 * 起飞点扫描 → 走到起飞点 → 对准 → 起飞 → 上升 → 巡航 → 逼近 → 下降 → 步行 → 到达收尾。
 * 每段结束时打一行带时间戳的 INFO，最后再打一行总耗时 —— 想优化速度时不需要猜是哪一段慢。
 *
 * <p>打点由两层共同驱动：{@link LocalFlightManager} 的状态机（起飞前那几段）与
 * {@link FlightController} 的相位（飞行中那几段）。{@link #mark} 幂等：同名的连续打点不会
 * 重复开段，跨层切换自然接力。
 *
 * <p>纯静态、单线程（客户端主线程）使用；{@link #begin} 清空上一趟。
 */
public final class FlightTimeline {

    /** 下单时刻（本趟总时长起点）。 */
    private static long orderAt;
    /** 当前段名/起点；null = 没有在跑。 */
    private static String segName;
    private static long segAt;
    /** 各段累计（同名段会被合并，例如反复重发寻路仍算「走到起飞点」）。 */
    private static final java.util.LinkedHashMap<String, Long> totals = new java.util.LinkedHashMap<>();

    private FlightTimeline() {}

    /** 下单：清空并开第一段。 */
    public static synchronized void begin(String firstSeg) {
        totals.clear();
        orderAt = System.currentTimeMillis();
        segName = firstSeg;
        segAt = orderAt;
    }

    /** 打点：结束上一段、开新段。同名重复调用无副作用。 */
    public static synchronized void mark(String name) {
        if (segName == null) return;              // 没在计时（不在飞行流程里）
        if (name == null || name.equals(segName)) return;
        long now = System.currentTimeMillis();
        long ms = now - segAt;
        totals.merge(segName, ms, Long::sum);
        System.out.println("[Oleda][flight] 分段: " + segName + " " + fmtSec(ms)
                + "  (t+" + fmtSec(now - orderAt) + ")");
        segName = name;
        segAt = now;
    }

    /** 收尾：结束当前段、打总账。 */
    public static synchronized void finish(String outcome) {
        if (segName == null) return;
        long now = System.currentTimeMillis();
        totals.merge(segName, now - segAt, Long::sum);
        System.out.println("[Oleda][flight] 分段: " + segName + " " + fmtSec(now - segAt)
                + "  (t+" + fmtSec(now - orderAt) + ")");
        segName = null;
        StringBuilder sb = new StringBuilder();
        for (var e : totals.entrySet()) {
            if (sb.length() > 0) sb.append(" + ");
            sb.append(e.getKey()).append(' ').append(fmtSec(e.getValue()));
        }
        System.out.println("[Oleda][flight] 全流程(" + outcome + "): 总 " + fmtSec(now - orderAt)
                + " = " + sb);
    }

    /** 某个时刻距下单多少秒；没在计时给 -1（ETA 历史的「起飞前」段 / 飞行中 ETA 用）。 */
    public static synchronized double secondsSinceOrder(long at) {
        return segName == null ? -1 : Math.max(0, (at - orderAt) / 1000.0);
    }

    /** 下单时刻（ms）；没在计时给 0。 */
    public static synchronized long orderAtMs() {
        return segName == null ? 0L : orderAt;
    }

    /** 是否在计时（供 FlightController 判断要不要采速度序列）。 */
    public static synchronized boolean active() {
        return segName != null;
    }

    private static String fmtSec(long ms) {
        return String.format(java.util.Locale.ROOT, "%.1fs", ms / 1000.0);
    }
}
