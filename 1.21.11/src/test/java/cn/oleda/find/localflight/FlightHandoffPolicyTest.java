package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FlightHandoffPolicyTest {
    @Test
    void botOrderReleasesAnExistingLocalFlightOnlyOnceTheRequestIsReady() {
        assertTrue(FlightHandoffPolicy.shouldReleaseLocalForBot(true, true));
        assertFalse(FlightHandoffPolicy.shouldReleaseLocalForBot(false, true));
        assertFalse(FlightHandoffPolicy.shouldReleaseLocalForBot(true, false));
    }
}
