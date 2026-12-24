package cn.oleda.find.localflight;

import net.minecraft.world.InteractionHand;

/**
 * Hard ownership boundary for the opt-in riptide cadence. Input ownership is
 * limited to the usable main-hand trident; every other item remains vanilla.
 */
public final class RiptideFireworkInteractionPolicy {
    private RiptideFireworkInteractionPolicy() {
    }

    public static boolean ownsUse(boolean modeActive, boolean mainHandTrident,
                                  boolean tridentUsable, boolean flightRunning,
                                  boolean screenOpen, boolean overlayOpen,
                                  boolean gameModeReady) {
        return modeActive
                && mainHandTrident
                && tridentUsable
                && !flightRunning
                && !screenOpen
                && !overlayOpen
                && gameModeReady;
    }

    public static boolean normalFirstPersonHand(boolean modeActive,
                                                boolean mainHandTrident) {
        return modeActive && mainHandTrident;
    }

    public static boolean normalFirstPersonHand(boolean modeActive,
                                                boolean mainHandTrident,
                                                InteractionHand hand) {
        return hand == InteractionHand.MAIN_HAND
                && normalFirstPersonHand(modeActive, mainHandTrident);
    }

    public static boolean showChargeHud(boolean modeActive, boolean hudEnabled,
                                        boolean playerPresent, boolean screenOpen,
                                        boolean charging, boolean usableTrident) {
        return modeActive
                && hudEnabled
                && playerPresent
                && !screenOpen
                && (charging || usableTrident);
    }
}
