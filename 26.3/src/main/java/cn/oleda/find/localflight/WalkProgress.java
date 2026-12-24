package cn.oleda.find.localflight;

/**
 * 「离目标还剩多远 / 出发时有多远」换成 0..1 的进度(2026-12-20 主人:「另外给降落后的寻路收尾也加入这个进度显示」)。
 * 纯计算,便于单测;读距离的地方在 {@code LocalFlightManager}(近距离不飞直接走过去的那一段)和
 * {@code FlightController}(飞完降落后的步行段),两边给 Loading 盒背景进度条同一个读数口径。
 */
public final class WalkProgress {
    private WalkProgress() {
    }

    /** 出发时的距离:不足 1 格按 1 格算(否则走半格就是 100%),无效值也按 1 格。 */
    public static double start(double distance) {
        return distance > 0 && Double.isFinite(distance) ? Math.max(1.0, distance) : 1.0;
    }

    /** 还剩 {@code remaining} 格时的进度,夹在 0..1;距离无效时给 0(宁可不动,不要乱跳)。 */
    public static double fraction(double remaining, double startDist) {
        if (!(startDist > 0) || !Double.isFinite(startDist) || Double.isNaN(remaining)) return 0;
        return Math.max(0, Math.min(1, 1 - remaining / startDist));
    }
}
