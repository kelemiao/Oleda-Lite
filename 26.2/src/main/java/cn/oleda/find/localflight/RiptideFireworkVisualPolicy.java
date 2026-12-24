package cn.oleda.find.localflight;

/** Keeps automatic cadence releases silent while preserving physical-click feedback. */
final class RiptideFireworkVisualPolicy {
    enum ReleaseTrigger {
        PLAYER_CLICK,
        AUTOMATIC_CADENCE
    }

    private RiptideFireworkVisualPolicy() {
    }

    static boolean swingOnRelease(ReleaseTrigger trigger) {
        return trigger == ReleaseTrigger.PLAYER_CLICK;
    }
}
