package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class TakeoffFallAssistTest {
	@Test
	void takeoffFallAssistIsDisabled() {
		assertFalse(TakeoffFallAssist.ENABLED);
		assertFalse(TakeoffFallAssist.shouldBootstrap(true, true, 3, 298.0, 298.8));
		assertFalse(TakeoffFallAssist.shouldApply(
				true, true, false, 298.0, 325.0, 321.5, -0.4));
	}

	@Test
	void bootstrapsOnlyAfterThreeRealReleasesAndEffectivelyNoRise() {
		assertFalse(TakeoffFallAssist.shouldBootstrap(true, true, 2, 298.0, 298.8));
		assertFalse(TakeoffFallAssist.shouldBootstrap(true, true, 3, 298.0, 299.4));
		assertFalse(TakeoffFallAssist.shouldBootstrap(true, true, 3, 298.0, 299.5));
	}

	@Test
	void bootstrapNeverRunsOutsideActivatedRiptideAscent() {
		assertFalse(TakeoffFallAssist.shouldBootstrap(false, true, 3, 298.0, 298.8));
		assertFalse(TakeoffFallAssist.shouldBootstrap(true, false, 3, 298.0, 298.8));
	}

	@Test
	void ignoresMovementBeforeARealTakeoffIsConfirmed() {
		assertFalse(TakeoffFallAssist.shouldApply(
				true, true, false, 298.0, 301.9, 298.5, -0.4));
	}

	@Test
	void ignoresRisingAndNegligibleDips() {
		assertFalse(TakeoffFallAssist.shouldApply(
				true, true, false, 298.0, 325.0, 322.6, -0.4));
		assertFalse(TakeoffFallAssist.shouldApply(
				true, true, false, 298.0, 325.0, 321.0, 0.1));
	}

	@Test
	void ignoresLongFallsOutsideTheBriefAssistWindow() {
		assertFalse(TakeoffFallAssist.shouldApply(
				true, true, false, 298.0, 325.0, 312.0, -1.4));
	}

	@Test
	void neverAssistsOutsideActivatedRiptideAscent() {
		assertFalse(TakeoffFallAssist.shouldApply(
				false, true, false, 298.0, 325.0, 321.5, -0.4));
		assertFalse(TakeoffFallAssist.shouldApply(
				true, false, false, 298.0, 325.0, 321.5, -0.4));
		assertFalse(TakeoffFallAssist.shouldApply(
				true, true, true, 298.0, 325.0, 321.5, -0.4));
	}

	@Test
	void raisesOnlyDownwardVerticalVelocity() {
		assertEquals(0.42, TakeoffFallAssist.assistedVerticalVelocity(-1.4), 1e-9);
		assertEquals(0.8, TakeoffFallAssist.assistedVerticalVelocity(0.8), 1e-9);
	}

	@Test
	void takeoffBootstrapOverridesVerticalVelocityWithoutTouchingOtherAxes() {
		assertEquals(0.42, TakeoffFallAssist.bootstrapVerticalVelocity(), 1e-9);
	}
}
