package cn.oleda.find.localflight;

/**
 * Plans a non-firing cancellation.
 *
 * <p>There is deliberately no RELEASE action: normal release is the impulse.
 * A carried-slot round trip makes the server call stopUsingItem without a
 * RELEASE_USE_ITEM packet.
 */
final class RiptideFireworkCancelPolicy {
    enum Action {
        NONE,
        LOCAL_ONLY,
        SLOT_BARRIER
    }

    private RiptideFireworkCancelPolicy() {
    }

    static Action action(boolean controllerOwnsCharge, boolean vanillaUsing,
                         boolean alternateSlotAvailable) {
        if (!controllerOwnsCharge) {
            return Action.NONE;
        }
        if (!vanillaUsing || !alternateSlotAvailable) {
            return Action.LOCAL_ONLY;
        }
        return Action.SLOT_BARRIER;
    }
}
