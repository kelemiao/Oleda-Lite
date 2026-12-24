package cn.oleda.find.localflight;

/** Per-flight allowance for ticks that add horizontal cruise speed. No movement is changed here. */
final class CruiseCoverageBudget {
    private static final long SCALE = 1_000_000;
    private final long fraction;
    private long ticks;
    private long used;
    private long lastGranted = -1;
    private long lastDenied = -1;
    private long denied;

    CruiseCoverageBudget(double percent) {
        double bounded = Double.isFinite(percent) ? Math.max(0, Math.min(100, percent)) : 0;
        // Round down so fractional percentages cannot grant more than requested.
        fraction = (long) Math.floor(bounded * (SCALE / 100));
    }

    void nextTick() {
        if (ticks < Long.MAX_VALUE) ticks++;
    }

    boolean tryAcquire() {
        long allowance = (ticks / SCALE) * fraction + (ticks % SCALE) * fraction / SCALE;
        if (ticks > 0 && lastGranted != ticks && used < allowance) {
            lastGranted = ticks;
            used++;
            return true;
        }
        if (ticks > 0 && lastDenied != ticks) {
            lastDenied = ticks;
            denied++;
        }
        return false;
    }

    long usedTicks() { return used; }
    long deniedTicks() { return denied; }
}
