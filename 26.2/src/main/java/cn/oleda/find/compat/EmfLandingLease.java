package cn.oleda.find.compat;

/**
 * Keeps EMF on the vanilla model through the complete local-flight lifecycle
 * and a short stable ground window. This prevents EMF from re-reading a
 * residual riptide/elytra pose on the landing tick.
 */
public final class EmfLandingLease {
    private final int requiredStableTicks;
    private boolean held;
    private int stableTicks;

    public EmfLandingLease(int requiredStableTicks) {
        this.requiredStableTicks = Math.max(0, requiredStableTicks);
    }

    static boolean shouldHold(boolean pinRequested, boolean flightActive,
                              boolean playerPresent, boolean stableForRelease) {
        return playerPresent && (pinRequested || flightActive || !stableForRelease);
    }

    static boolean isStableForRelease(boolean onGround, boolean fallFlying,
                                      boolean autoSpinAttack, boolean usingItem,
                                      boolean inWater) {
        return onGround && !fallFlying && !autoSpinAttack && !usingItem && !inWater;
    }

    boolean update(boolean pinRequested, boolean flightActive,
                   boolean playerPresent, boolean stableForRelease) {
        if (!playerPresent) {
            held = false;
            stableTicks = 0;
            return false;
        }
        if (pinRequested || flightActive) {
            held = true;
            stableTicks = 0;
            return true;
        }
        if (!held) return false;
        if (!stableForRelease) {
            stableTicks = 0;
            return true;
        }
        stableTicks++;
        if (stableTicks < requiredStableTicks) return true;
        held = false;
        stableTicks = 0;
        return false;
    }

    boolean held() {
        return held;
    }

    void reset() {
        held = false;
        stableTicks = 0;
    }
}
