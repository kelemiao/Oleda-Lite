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

    /**
     * The mode can own a release before the tick loop has made its charging
     * flags visible. Arm protection from the screen-open boundary itself so a
     * later {@code releaseAll()} cannot race the controller state machine.
     */
    static boolean shouldArmInterfaceReleaseGuard(boolean screenOpening,
                                                  boolean modeActive,
                                                  boolean flightOwnsUse) {
        return screenOpening && (modeActive || flightOwnsUse);
    }

    /**
     * The custom point selector is not a vanilla {@link net.minecraft.client.gui.screens.Screen}.
     * It needs a persistent gate in the controller tick so ownership cannot be
     * reacquired after the one-shot screen-open cancellation.
     */
    static boolean shouldSuppressChargeWhileInterfaceOpen(boolean screenOpen,
                                                          boolean selectorOpen,
                                                          boolean modeActive,
                                                          boolean flightOwnsUse) {
        return (screenOpen || selectorOpen) && (modeActive || flightOwnsUse);
    }

    /**
     * The controller may cancel its local use state, but Minecraft can still
     * release a stale server use latch on any later tick while an interface is
     * open. A wall-clock transition window is unsafe because menu input can
     * change the controller state before the release packet is emitted.
     */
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
