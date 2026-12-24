package cn.oleda.find.localflight;

/** Main-hand trident timing shared by ascent and cruise. */
public final class TridentReleasePolicy {
    public static final int REQUIRED_RIPTIDE_USE_TICKS = 10;
    public static final long REQUIRED_RIPTIDE_USE_MS = REQUIRED_RIPTIDE_USE_TICKS * 50L;

    private TridentReleasePolicy() {
    }

    static boolean mayRelease(long elapsedMs, long minimumHoldMs, int itemUseTicks) {
        return elapsedMs >= minimumHoldMs && itemUseTicks >= REQUIRED_RIPTIDE_USE_TICKS;
    }

    /** Keep both real and visual uses out of the release tick, including catch-up ticks after a stall. */
    static boolean mayRestart(int releaseTick, int currentTick, long elapsedMs) {
        return releaseTick < 0 || (currentTick != releaseTick && elapsedMs >= 40);
    }

    static float launchPitchDegrees() {
        return -90.0F;
    }
}
