package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CruiseDivePolicyTest {

    @Test
    void atSpeedTrimRespondsToVerticalMomentumAndReducesPitchNearLevel() {
        double trim = FlightController.trimCruisePitch(0, 0, 30, 220, Math.toRadians(-5), 250, 12, 12);
        assertTrue(trim < 0 && trim > -1);
        assertTrue(FlightController.trimCruisePitch(0, 1, 30, 220, Math.toRadians(-5), 250, 12, 12) > trim);
        assertTrue(FlightController.trimCruisePitch(0, -1, 30, 220, Math.toRadians(-5), 250, 12, 12) < trim);
        assertEquals(0, FlightController.trimCruisePitch(1, 2, 30, 220, Math.toRadians(-5), 250, 12, -5));
        assertEquals(0, FlightController.trimCruisePitch(-15, 1, 30, 260, Math.toRadians(-5), 250, 12, -2));
    }

    @Test
    void trimRetainsAltitudeProtectionAndDisabledDiveSettings() {
        assertEquals(-20, FlightController.trimCruisePitch(31, 2, 30, 220, Math.toRadians(-5), 250, 12, -20));
        assertEquals(12, FlightController.trimCruisePitch(-31, -2, 30, 220, Math.toRadians(-5), 250, 12, 12));
        assertEquals(-2, FlightController.trimCruisePitch(-5, 0, 30, 220, Math.toRadians(-5), 0, 12, -2));
        assertEquals(12, FlightController.trimCruisePitch(-5, 0, 30, 80, Math.toRadians(-5), 250, 12, 12));
    }

    @Test
    void disabledWhenPitchOrSpeedThresholdIsZero() {
        assertFalse(FlightController.shouldCruiseDive(200.0, 0.0, 100.0, 250.0, 0.0));
        assertFalse(FlightController.shouldCruiseDive(200.0, 0.0, 100.0, 0.0, 12.0));
    }

    @Test
    void divesOnlyBelowTargetSpeedAndNotBelowTargetAltitude() {
        assertTrue(FlightController.shouldCruiseDive(240.0, -20.0, 100.0, 250.0, 12.0));
        assertFalse(FlightController.shouldCruiseDive(240.0, 20.0, 100.0, 250.0, 12.0));
        assertFalse(FlightController.shouldCruiseDive(250.0, -20.0, 100.0, 250.0, 12.0));
        assertFalse(FlightController.shouldCruiseDive(240.0, -100.0, 100.0, 250.0, 12.0));
    }

    @Test
    void legacyFiveBlockBandStillWorks() {
        assertTrue(FlightController.shouldCruiseDive(180.0, -4.0, 5.0, 250.0, 12.0));
        assertFalse(FlightController.shouldCruiseDive(180.0, -5.0, 5.0, 250.0, 12.0));
    }

    @Test
    void altitudeCorrectionOverridesTheHeldChargePitch() {
        assertEquals(-20.0, FlightController.cruiseControlPitchDeg(
                101.0, 100.0, 200.0, true, Math.toRadians(-5.0), -2.0, 250.0, 12.0), 1e-9);
        assertEquals(12.0, FlightController.cruiseControlPitchDeg(
                -101.0, 100.0, 200.0, true, Math.toRadians(-5.0), -2.0, 250.0, 12.0), 1e-9);
    }

    @Test
    void belowTargetInsideBandNeverDivesAndUsesTheMoreUpwardPitch() {
        assertEquals(-5.0, FlightController.cruiseControlPitchDeg(
                20.0, 30.0, 200.0, true, Math.toRadians(-5.0), -2.0, 250.0, 12.0), 1e-9);
        assertEquals(12.0, FlightController.cruiseControlPitchDeg(
                -20.0, 30.0, 200.0, true, Math.toRadians(-5.0), -2.0, 250.0, 12.0), 1e-9);
    }
}
