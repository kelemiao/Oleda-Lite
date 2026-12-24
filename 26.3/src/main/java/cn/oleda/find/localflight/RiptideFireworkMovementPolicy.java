package cn.oleda.find.localflight;

/** Narrow gate for the client-side use-item movement compensation. */
final class RiptideFireworkMovementPolicy {
    private RiptideFireworkMovementPolicy() {
    }

    static boolean compensate(boolean modeActive, boolean charging, boolean usingItem,
                              boolean mainHandTrident, boolean flightRunning,
                              boolean screenOpen, boolean overlayOpen) {
        return modeActive
                && charging
                && usingItem
                && mainHandTrident
                && !flightRunning
                && !screenOpen
                && !overlayOpen;
    }

    static boolean maintainSprint(boolean modeActive, boolean charging, boolean usingItem,
                                  boolean mainHandTrident, boolean flightRunning,
                                  boolean screenOpen, boolean overlayOpen,
                                  boolean forwardImpulse, boolean sprintRequested,
                                  boolean permanentSprint, boolean canSprint) {
        return compensate(modeActive, charging, usingItem, mainHandTrident,
                flightRunning, screenOpen, overlayOpen)
                && forwardImpulse
                && (sprintRequested || permanentSprint)
                && canSprint;
    }

}
