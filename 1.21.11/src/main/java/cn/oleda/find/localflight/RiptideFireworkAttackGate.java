package cn.oleda.find.localflight;

/**
 * Coordinates left-click attacks with the background riptide charge.
 *
 * <p>The attack itself must reach vanilla. This gate only decides when the
 * controller should cancel its synthetic use and when it may resume charging.
 */
final class RiptideFireworkAttackGate {
    enum Action {
        NONE,
        CANCEL_AND_HOLD,
        HOLD,
        RESUME
    }

    private boolean suspended;

    Action update(boolean modeOwnsUse, boolean charging, boolean attackDown) {
        if (!modeOwnsUse) {
            suspended = false;
            return Action.NONE;
        }
        if (attackDown) {
            if (!suspended) {
                suspended = true;
                return charging ? Action.CANCEL_AND_HOLD : Action.HOLD;
            }
            return Action.HOLD;
        }
        if (suspended) {
            suspended = false;
            return Action.RESUME;
        }
        return Action.NONE;
    }

    void reset() {
        suspended = false;
    }
}
