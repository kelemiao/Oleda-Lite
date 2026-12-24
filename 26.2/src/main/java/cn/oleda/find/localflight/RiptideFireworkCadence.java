package cn.oleda.find.localflight;

/**
 * Keeps player-triggered riptide releases predictable while handing rapid
 * repeated use to the same timed cadence used by automatic flight.
 */
public final class RiptideFireworkCadence {
    public enum ClickResult {
        RELEASE,
        QUEUE,
        AUTO_ASSIST
    }

    public enum TickResult {
        NONE,
        RELEASE,
        EXIT_AUTO
    }

    private final long safeChargeMs;
    private final long autoExitMs;

    private long lastClickAt = Long.MIN_VALUE;
    private boolean queuedRelease;
    private boolean autoAssistActive;

    public RiptideFireworkCadence(long safeChargeMs, long autoExitMs) {
        if (safeChargeMs <= 0L) {
            throw new IllegalArgumentException("safeChargeMs must be positive");
        }
        if (autoExitMs <= 0L) {
            throw new IllegalArgumentException("autoExitMs must be positive");
        }
        this.safeChargeMs = safeChargeMs;
        this.autoExitMs = autoExitMs;
    }

    public ClickResult onUseClick(long nowMs, boolean chargeReady) {
        boolean hasPreviousClick = lastClickAt != Long.MIN_VALUE;
        long clickGap = hasPreviousClick ? nowMs - lastClickAt : Long.MAX_VALUE;
        boolean rapidRepeat = hasPreviousClick && clickGap < safeChargeMs;
        lastClickAt = nowMs;

        // A click that has returned to the manual safe interval releases the
        // cadence immediately. Faster clicks only renew the automatic lease;
        // tick() remains the sole release owner while that lease is active.
        if (autoAssistActive) {
            if (!rapidRepeat) {
                autoAssistActive = false;
                queuedRelease = false;
                if (chargeReady) {
                    return ClickResult.RELEASE;
                }
                queuedRelease = true;
                return ClickResult.QUEUE;
            }
            queuedRelease = false;
            return ClickResult.AUTO_ASSIST;
        }

        if (rapidRepeat) {
            queuedRelease = false;
            autoAssistActive = true;
            return ClickResult.AUTO_ASSIST;
        }

        autoAssistActive = false;
        if (chargeReady) {
            queuedRelease = false;
            return ClickResult.RELEASE;
        }

        queuedRelease = true;
        return ClickResult.QUEUE;
    }

    public TickResult tick(long nowMs, boolean chargeReady) {
        if (autoAssistActive) {
            if (nowMs - lastClickAt >= autoExitMs) {
                autoAssistActive = false;
                queuedRelease = false;
                return TickResult.EXIT_AUTO;
            }
            if (chargeReady) {
                return TickResult.RELEASE;
            }
            return TickResult.NONE;
        }

        if (queuedRelease && chargeReady) {
            queuedRelease = false;
            return TickResult.RELEASE;
        }
        return TickResult.NONE;
    }

    public boolean autoAssistActive() {
        return autoAssistActive;
    }

    public void reset() {
        lastClickAt = Long.MIN_VALUE;
        queuedRelease = false;
        autoAssistActive = false;
    }
}
