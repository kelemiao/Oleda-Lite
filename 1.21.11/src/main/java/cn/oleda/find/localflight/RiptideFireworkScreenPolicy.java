package cn.oleda.find.localflight;

/** Keeps screen transitions ahead of vanilla's key-release path. */
final class RiptideFireworkScreenPolicy {
    private RiptideFireworkScreenPolicy() {
    }

    static boolean shouldCancelBeforeScreen(boolean screenOpening,
                                            boolean modeActive,
                                            boolean flightOwnsUse,
                                            boolean controllerCharging,
                                            boolean syntheticUseHeld,
                                            boolean vanillaUsing) {
        return shouldArmInterfaceReleaseGuard(screenOpening, modeActive, flightOwnsUse)
                && (controllerCharging || syntheticUseHeld || vanillaUsing);
    }

    /** Arms before controller flags become visible to the subsequent release. */
    static boolean shouldArmInterfaceReleaseGuard(boolean screenOpening,
                                                  boolean modeActive,
                                                  boolean flightOwnsUse) {
        return screenOpening && (modeActive || flightOwnsUse);
    }

    /**
     * The point selector is not a vanilla screen, so a one-shot setScreen
     * hook is insufficient. Keep the charge gate closed until its stage exits.
     */
    static boolean shouldSuppressChargeWhileInterfaceOpen(boolean screenOpen,
                                                          boolean selectorOpen,
                                                          boolean modeActive,
                                                          boolean flightOwnsUse) {
        return (screenOpen || selectorOpen) && (modeActive || flightOwnsUse);
    }

    static boolean shouldSuppressVanillaRelease(boolean interfaceOpen,
                                                boolean modeActive,
                                                boolean mainHandTrident,
                                                boolean flightOwnsUse) {
        return interfaceOpen
                && modeActive
                && mainHandTrident
                && !flightOwnsUse;
    }

    /**
     * Decides what happens to a physical use click while an interface is open.
     * A vanilla {@code Screen} owns its own right-click (map menus, inventory,
     * chat) and the open point selector consumes clicks in its own mouse mixin.
     * Only the selector's closing frames have no owner, so that press is kept
     * from in-game item use; a release always passes through.
     */
    static boolean shouldConsumeUseWhileInterfaceOpen(boolean screenOpen,
                                                      boolean selectorAcceptingInput,
                                                      boolean release) {
        return !screenOpen && !selectorAcceptingInput && !release;
    }
}
