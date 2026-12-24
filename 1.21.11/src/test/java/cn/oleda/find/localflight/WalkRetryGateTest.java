package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WalkRetryGateTest {
    @Test
    void waitsWhileBaritoneEnvironmentIsNotReadyThenDispatchesOnFirstReadyTick() {
        WalkRetryGate gate = new WalkRetryGate(2);
        gate.start();

        assertEquals(WalkRetryGate.Decision.WAIT, gate.next(false, false));
        assertEquals(WalkRetryGate.Decision.WAIT, gate.next(false, false));
        assertEquals(WalkRetryGate.Decision.INITIAL, gate.next(false, true));
    }

    @Test
    void failedIdlePathRetriesImmediatelyOnTheNextReadyTick() {
        WalkRetryGate gate = new WalkRetryGate(2);
        gate.start();

        assertEquals(WalkRetryGate.Decision.INITIAL, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.ACTIVE, gate.next(true, true));
        assertEquals(WalkRetryGate.Decision.RETRY, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.RETRY, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.EXHAUSTED, gate.next(false, true));
    }

    @Test
    void readyEnvironmentDoesNotBypassCircuitBreaker() {
        WalkRetryGate gate = new WalkRetryGate(1);
        gate.start();

        assertEquals(WalkRetryGate.Decision.INITIAL, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.RETRY, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.EXHAUSTED, gate.next(false, true));
    }

    @Test
    void activePathCalculationDoesNotClearPreviousFailedAttempts() {
        WalkRetryGate gate = new WalkRetryGate(2);
        gate.start();

        assertEquals(WalkRetryGate.Decision.INITIAL, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.ACTIVE, gate.next(true, true));
        assertEquals(WalkRetryGate.Decision.RETRY, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.ACTIVE, gate.next(true, true));
        assertEquals(WalkRetryGate.Decision.RETRY, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.ACTIVE, gate.next(true, true));
        assertEquals(WalkRetryGate.Decision.EXHAUSTED, gate.next(false, true));
    }

    @Test
    void retryBudgetIsClearedIntoANewWalkAttempt() {
        WalkRetryGate gate = new WalkRetryGate(1);
        gate.start();
        assertEquals(WalkRetryGate.Decision.INITIAL, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.RETRY, gate.next(false, true));
        assertEquals(WalkRetryGate.Decision.EXHAUSTED, gate.next(false, true));

        gate.reset();
        gate.start();

        assertEquals(WalkRetryGate.Decision.INITIAL, gate.next(false, true));
    }

    @Test
    void nearbyArrivalFallbackStillRequiresBothHorizontalAndVerticalProximity() {
        assertTrue(FlightController.isWalkNearbyArrival(8.0, 3.0));
        assertFalse(FlightController.isWalkNearbyArrival(1.0, 72.0));
        assertFalse(FlightController.isWalkNearbyArrival(9.0, 0.0));
        assertFalse(FlightController.isWalkNearbyArrival(0.0, 4.0));
    }

    @Test
    void descentGuardUsesTheSameNearGroundPolicyAsFlightLanding() {
        assertEquals(13.0, FlightController.safeDescentSpeed(13.0, 20.0, 20.0, 0.5, 2.0, true), 1e-9);
        assertEquals(0.25, FlightController.safeDescentSpeed(13.0, 2.0, 2.0, 0.5, 2.0, true), 1e-9);
        assertEquals(0.5, FlightController.safeDescentSpeed(13.0, 20.0, 20.0, 0.5, 2.0, false), 1e-9);
    }
}
