package cn.oleda.find.localflight;

import java.util.Locale;

/** Pure text formatting shared by the manual riptide HUD and its regression tests. */
public final class RiptideFireworkHudText {
    private RiptideFireworkHudText() {
    }

    public static String metrics(double speedMps, double peakMps) {
        return String.format(Locale.ROOT, "速度 %.0fm/s · 峰值 %.0fm/s", speedMps, peakMps);
    }

    public static String status(
            boolean autoAssist, boolean ready, boolean charging, long clickIntervalMs) {
        StringBuilder out = new StringBuilder(autoAssist ? "自动时序" : "手动");
        out.append(" · ");
        out.append(ready ? "已就绪" : charging ? "蓄力中" : "待命");
        if (clickIntervalMs >= 0L) {
            out.append(" · 间隔 ").append(clickIntervalMs).append("ms");
        }
        return out.toString();
    }
}
