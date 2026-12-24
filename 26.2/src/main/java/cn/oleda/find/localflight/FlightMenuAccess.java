package cn.oleda.find.localflight;

/** UI/world-state gate for opening and retargeting a local flight in the air. */
final class FlightMenuAccess {
    private FlightMenuAccess() {
    }

    static boolean canRetarget(LocalFlightManager.State state, boolean onGround) {
        if (state == null || onGround) return false;
        return switch (state) {
            case CINE_ASCENT, FLY, EMERGENCY_GLIDE, CINE_ARRIVAL, CINE_OUT -> true;
            default -> false;
        };
    }

    static boolean canOpen(LocalFlightManager.State state, boolean onGround,
                           boolean otherScreenOpen, boolean takeoffMaskOpen) {
        return canRetarget(state, onGround) && (!otherScreenOpen || takeoffMaskOpen);
    }
}
