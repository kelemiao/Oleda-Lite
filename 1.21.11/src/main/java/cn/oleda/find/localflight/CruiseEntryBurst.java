package cn.oleda.find.localflight;

/**
 * Bounded fast cadence for the first few cruise kicks.
 *
 * <p>The vertical takeoff leaves the player with almost no horizontal speed. Reusing the
 * normal cruise cadence spends six seconds rebuilding to 180 m/s. This state machine only
 * shortens the first few kick intervals and holds; it never writes velocity.
 */
final class CruiseEntryBurst {

    static final long INTERVAL_MS = CruiseRecoveryBurst.INTERVAL_MS;
    static final long HOLD_MS = CruiseRecoveryBurst.HOLD_MS;
    static final long MAX_MS = 5_200L;
    static final double TARGET_MPS = 200.0;
    static final long STABLE_MS = 250L;
    static final int MAX_KICKS = 6;

    enum End {
        NONE,
        TIMEOUT,
        SPEED,
        KICKS,
        CANCELLED
    }

    private boolean active;
    private long startedAt;
    private long aboveSince;
    private int kicks;

    boolean start(long nowMs) {
        if (active) return false;
        active = true;
        startedAt = nowMs;
        aboveSince = 0;
        kicks = 0;
        return true;
    }

    End observe(long nowMs, double speedMps) {
        if (!active) return End.NONE;
        if (nowMs - startedAt >= MAX_MS) return end(End.TIMEOUT);
        if (speedMps >= TARGET_MPS) {
            if (aboveSince == 0) aboveSince = nowMs;
            if (nowMs - aboveSince >= STABLE_MS) return end(End.SPEED);
        } else {
            aboveSince = 0;
        }
        return End.NONE;
    }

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
