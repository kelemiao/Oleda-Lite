package cn.oleda.find.localflight;

/** Tracks meaningful progress toward a walk goal, including while Baritone stays active. */
final class WalkProgressWatchdog {
    private final long timeoutMs;
    private final double minImprovement;
    private double bestDistance;
    private long lastProgressAt = Long.MIN_VALUE;

    WalkProgressWatchdog(long timeoutMs, double minImprovement) {
        this.timeoutMs = Math.max(0L, timeoutMs);
        this.minImprovement = Math.max(0.0, minImprovement);
    }

    void start(double distance, long now) {
        bestDistance = distance;
        lastProgressAt = now;
    }

    boolean record(double distance, long now) {
        if (lastProgressAt == Long.MIN_VALUE || !Double.isFinite(distance)) {
            start(distance, now);
            return false;
        }
        if (distance <= bestDistance - minImprovement) {
            bestDistance = distance;
            lastProgressAt = now;
            return true;
        }
        return false;
    }

    boolean stalled(long now) {
        return lastProgressAt != Long.MIN_VALUE && now - lastProgressAt >= timeoutMs;
    }

    void reset() {
        bestDistance = Double.POSITIVE_INFINITY;
        lastProgressAt = Long.MIN_VALUE;
    }
}
