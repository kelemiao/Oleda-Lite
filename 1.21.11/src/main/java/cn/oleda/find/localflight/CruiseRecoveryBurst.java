package cn.oleda.find.localflight;

/**
 * Short, bounded cadence burst used only after a server position correction.
 *
 * <p>The server resets horizontal momentum when it teleports a flying player back into its
 * authoritative position. The normal 970-1070 ms cadence then spends five to seven seconds
 * rebuilding speed. This state machine shortens only the first few kick cycles after that
 * correction, then hands control back to the tuned cruise cadence.
 *
 * <p>This class deliberately has no Minecraft dependency and never writes velocity. It only
 * selects an interval and hold duration for the existing legal use/release path.
 */
final class CruiseRecoveryBurst {

    // A full charge plus a separate tick for the next use, including after a late release.
    static final long HOLD_MS = 550L;
    static final long INTERVAL_MS = HOLD_MS + 50L;
    static final long MAX_MS = 6_500L;
    static final double RECOVERED_MPS = 200.0;
    static final long STABLE_MS = 250L;
    static final int MAX_KICKS = 7;
    /**
     * r15（2026-12-15）：8000 → 1500。14:03 那趟 36.35 秒拉回后 7.15 秒（43.5 秒）又来一次，
     * 8 秒冷却把第二次恢复档挡在门外（改走连踢档 + 塌陷看门狗误触发，t200 3.10 秒）。
     * 冷却只防同一轮拉回的连续位置包重复开档（active 也挡着），1.5 秒足够。
     */
    static final long COOLDOWN_MS = 1_500L;

    enum End {
        NONE,
        TIMEOUT,
        SPEED,
        KICKS,
        CANCELLED
    }

    private boolean active;
    private long startedAt;
    private long lastStartedAt;
    private long aboveSince;
    private int kicks;

    /** Starts a new burst unless one is active or the cooldown has not elapsed. */
    boolean start(long nowMs) {
        if (active) return false;
        if (lastStartedAt > 0 && nowMs - lastStartedAt < COOLDOWN_MS) return false;
        active = true;
        startedAt = nowMs;
        lastStartedAt = nowMs;
        aboveSince = 0;
        kicks = 0;
        return true;
    }

    /** A second correction during the stable-speed check consumes the old momentum.
     * Give the new climb its own release count within the original time limit. */
    boolean restartAfterCorrection(long nowMs) {
        if (!active || aboveSince == 0 || nowMs - startedAt >= MAX_MS) return false;
        aboveSince = 0;
        kicks = 0;
        return true;
    }

    /** Samples recovered speed and enforces the hard wall-clock bound. */
    End observe(long nowMs, double speedMps) {
        if (!active) return End.NONE;
        if (nowMs - startedAt >= MAX_MS) return end(End.TIMEOUT);
        if (speedMps >= RECOVERED_MPS) {
            if (aboveSince == 0) aboveSince = nowMs;
            if (nowMs - aboveSince >= STABLE_MS) return end(End.SPEED);
        } else {
            aboveSince = 0;
        }
        return End.NONE;
    }

    /** An interrupted use consumes wall time but no release budget. */
    End noteRelease(boolean completed) {
        if (!active || !completed) return End.NONE;
        kicks++;
        return kicks >= MAX_KICKS ? end(End.KICKS) : End.NONE;
    }

    End cancel() {
        return active ? end(End.CANCELLED) : End.NONE;
    }

    long capInterval(long baseMs) {
        return active ? Math.min(baseMs, INTERVAL_MS) : baseMs;
    }

    long capHold(long baseMs) {
        return active ? Math.min(baseMs, HOLD_MS) : baseMs;
    }

    boolean active() {
        return active;
    }

    int kicks() {
        return kicks;
    }

    private End end(End reason) {
        active = false;
        aboveSince = 0;
        return reason;
    }
}
