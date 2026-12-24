package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LandingDescentTest {
    private FlightParams params() {
        FlightParams p = FlightParams.fromJson(new com.google.gson.JsonObject());
        p.descendFastThreshold = 50;
        p.descendMidThreshold = 5;
        p.descendFastSpeed = 18;
        p.descendMidSpeed = 5;
        p.descendSlowSpeed = .5;
        return p;
    }

    @Test void distantSafePlatformIsAlignedBeforeDescendingOverUnverifiedGround() {
        assertTrue(LandingDescent.needsAlignment(16));
        assertTrue(LandingDescent.needsAlignment(128));
        assertFalse(LandingDescent.needsAlignment(1.5));
    }

    @Test void emergencyAndNormalUseTheSameFastProfileAndGroundGuards() {
        var descent = new LandingDescent();
        var p = params();
        assertEquals(18, descent.speed(p, 550, 64, true));
        assertEquals(5, descent.speed(p, 12, 64, true));
        assertEquals(.25, descent.speed(p, 2, 2, true));
        assertEquals(.25, descent.speed(p, 550, 0, true));
        assertEquals(.5, descent.speed(p, 550, 64, false));
    }

    @Test void actualSlowDescentBacksOffWithElapsedTimeAndFreshLandingResetsIt() {
        var descent = new LandingDescent();
        var p = params();
        descent.observe(p, 1000, 650, 18);
        assertEquals(0, descent.step());
        descent.observe(p, 3000, 646, 18);
        assertEquals(1, descent.step());
        assertEquals(5, descent.speed(p, 500, 64, true));
        descent.observe(p, 5000, 644, 5);
        assertEquals(2, descent.step());
        assertEquals(.5, descent.speed(p, 500, 64, true));
        descent.reset();
        assertEquals(18, descent.speed(p, 500, 64, true));
    }
}
