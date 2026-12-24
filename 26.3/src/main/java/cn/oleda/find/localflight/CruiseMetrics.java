package cn.oleda.find.localflight;

import java.util.Locale;

/** Per-flight measurements including entry, zero-speed intervals and recovery. */
final class CruiseMetrics {
    private long previousAt = -1;
    private double previousSpeed;
    private boolean recovering;
    private long elapsedMs;
    private long recoveryMs;
    private int recoveries;
    private double speedIntegral;

    void sample(long now, double speedMps, boolean recoveryActive) {
        if (previousAt >= 0) {
            long dt = Math.max(0, now - previousAt);
            elapsedMs += dt;
            speedIntegral += (previousSpeed + speedMps) * 0.5 * dt;
            if (recovering) recoveryMs += dt;
        }
        if (recoveryActive && !recovering) recoveries++;
        previousSpeed = speedMps;
        previousAt = now;
        recovering = recoveryActive;
    }

    String summary(double progressBlocks) {
        return String.format(Locale.ROOT,
                "ms=%d avg_mps=%.2f progress_mps=%.2f recoveries=%d recovery_ms=%d",
                elapsedMs, elapsedMs > 0 ? speedIntegral / elapsedMs : 0.0,
                elapsedMs > 0 ? progressBlocks * 1000 / elapsedMs : 0.0, recoveries, recoveryMs);
    }
}
