package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FlightMenuAccessTest {
    @Test
    void airborneFlightCanOpenAndRetargetFromTheMask() {
        for (LocalFlightManager.State state : new LocalFlightManager.State[]{
                LocalFlightManager.State.CINE_ASCENT,
                LocalFlightManager.State.FLY,
                LocalFlightManager.State.EMERGENCY_GLIDE,
                LocalFlightManager.State.CINE_ARRIVAL,
                LocalFlightManager.State.CINE_OUT}) {
            assertTrue(FlightMenuAccess.canRetarget(state, false), state.name());
            assertTrue(FlightMenuAccess.canOpen(state, false, false, true), state.name());
        }
    }

    @Test
    void groundedOrUnrelatedStatesKeepTheExistingScreenGuards() {
        assertFalse(FlightMenuAccess.canRetarget(LocalFlightManager.State.FLY, true));
        assertFalse(FlightMenuAccess.canOpen(LocalFlightManager.State.FLY, true, false, true));
        assertFalse(FlightMenuAccess.canRetarget(LocalFlightManager.State.GEAR_CHECK, false));
        assertFalse(FlightMenuAccess.canOpen(LocalFlightManager.State.FLY, false, true, false));
    }
}
