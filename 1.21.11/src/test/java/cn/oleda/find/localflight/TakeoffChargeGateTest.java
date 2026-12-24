package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TakeoffChargeGateTest {
	@Test
	void entryPrechargeOnlyStartsWithinEightVerticalGlideTicks() {
		assertFalse(TakeoffChargeGate.canReachEntrySoon(650 - 615.132, 85.189 / 20));
		assertTrue(TakeoffChargeGate.canReachEntrySoon(650 - 623.164, 78.711 / 20));
		assertFalse(TakeoffChargeGate.canReachEntrySoon(10, 0.4));
		assertFalse(TakeoffChargeGate.canReachEntrySoon(5, 4));
		assertFalse(TakeoffChargeGate.canReachEntrySoon(6, -1));
	}

	@Test
	void reservedChargeCannotTurnIntoAnExtraVerticalReleaseDuringClimb() {
		TakeoffChargeGate gate = new TakeoffChargeGate();
		gate.begin(1_000, 550);
		gate.reserveForEntry();
		gate.observeClimb(1);
		assertTrue(gate.reservedForEntry());
		assertFalse(gate.canRelease(1_600, 12));
		assertFalse(gate.canBeginNext(1_600, 20));
		gate.reset();
		assertFalse(gate.reservedForEntry());
		assertFalse(gate.isCharging());
	}

	@Test
	void stalledPrechargeReturnsToVerticalTimingWithoutSkippingHold() {
		TakeoffChargeGate gate = new TakeoffChargeGate();
		gate.begin(1_000, 550);
		gate.reserveForEntry();
		gate.observeClimb(0);
		assertFalse(gate.reservedForEntry());
		assertFalse(gate.canRelease(1_549, 10));
		assertFalse(gate.canRelease(1_550, 9));
		assertTrue(gate.canRelease(1_550, 10));
	}
	@Test
	void takeoffKicksUseConfiguredHoldWithoutATakeoffOnlyFloor() {
		assertEquals(550, TakeoffChargeGate.takeoffHoldMs(550));
		assertEquals(900, TakeoffChargeGate.takeoffHoldMs(900));
	}

	@Test
	void releaseWaitsForElapsedHoldAndTenRealUseTicks() {
		TakeoffChargeGate gate = new TakeoffChargeGate();
		gate.begin(1_000, 550);

		assertFalse(gate.canRelease(1_600, 9));
		assertFalse(gate.canRelease(1_549, 10));
		assertTrue(gate.canRelease(1_550, 10));
	}

	@Test
	void nextAscentChargeStartsOnlyAfterThePreviousRelease() {
		TakeoffChargeGate gate = new TakeoffChargeGate();
		gate.begin(1_000, 550);

		assertFalse(gate.canBeginNext(1_600, 32));
		gate.released(1_600, 32);
		assertFalse(gate.canBeginNext(1_649, 32));
		assertFalse(gate.canBeginNext(1_603, 33));
		assertTrue(gate.canBeginNext(1_649, 33));
		assertTrue(gate.canBeginNext(1_650, 33));
		gate.begin(1_650, 550);
		assertFalse(gate.canRelease(2_200, 9));
		assertTrue(gate.canRelease(2_200, 10));
	}

	@Test
	void resetCancelsChargingAndRemovesTheRelaunchDelay() {
		TakeoffChargeGate gate = new TakeoffChargeGate();
		gate.begin(1_000, 550);
		gate.released(1_600, 32);
		assertFalse(gate.canBeginNext(1_649, 32));
		gate.reset();

		assertFalse(gate.isCharging());
		assertFalse(gate.canRelease(2_000, 40));
		assertTrue(gate.canBeginNext(2_000, 32));
	}

	@Test
	void riptideTakeoffNeverFallsBackToAnInjectedGroundJump() {
		assertFalse(TakeoffChargeGate.shouldUseJumpFallback(true, true, -1, false));
		assertFalse(TakeoffChargeGate.shouldUseJumpFallback(true, true, -1, true));
		assertTrue(TakeoffChargeGate.shouldUseJumpFallback(false, true, -1, false));
		assertFalse(TakeoffChargeGate.shouldUseJumpFallback(false, false, -1, false));
	}

	@Test
	void coastsOnTheLastEveningKickAndAvoidsTheR21Overshoot() {
		assertTrue(TakeoffChargeGate.shouldStartNextAscentKick(225, 200, 8.0, 550, 30));
		assertFalse(TakeoffChargeGate.shouldStartNextAscentKick(143.7, 200, 8.5, 550, 30));
		assertFalse(TakeoffChargeGate.shouldStartNextAscentKick(109.1, 100, 8.2, 550, 30));
		assertFalse(TakeoffChargeGate.shouldStartNextAscentKick(5, 200, 0.0, 550, 30));
	}

	@Test
	void shortCoastStartsAChargeBeforeTheApexWithRoomForTheImpulse() {
		double dy = 187.6;
		double vy = 7.9;
		assertFalse(TakeoffChargeGate.shouldStartNextAscentKick(dy, 200, vy, 550, 30));
		for (int i = 0; i < 60 && !TakeoffChargeGate.shouldStartNextAscentKick(dy, 200, vy, 550, 30); i++) {
			vy = (vy - 0.08) * 0.98;
			dy -= vy;
		}
		assertTrue(vy > 1.0);
		assertTrue(TakeoffChargeGate.projectedRise(vy, -1) < dy - 5);
		double boostedRise = TakeoffChargeGate.projectedRise(vy, 11);
		assertTrue(boostedRise >= dy && boostedRise <= dy + 30);
		assertTrue(TakeoffChargeGate.shouldStartNextAscentKick(15, 200, 0, 550, 30));
	}

	@Test
	void waitsForTheLastImpulseNearCutoffButLetsNormalChargesOverlapLatency() {
		assertTrue(TakeoffChargeGate.awaitingMotion(1_000, 1_050, 0, 188, 200));
		assertFalse(TakeoffChargeGate.awaitingMotion(1_000, 1_100, 7.9, 182, 200));
		assertFalse(TakeoffChargeGate.awaitingMotion(1_000, 1_450, 0, 180, 200));
		assertFalse(TakeoffChargeGate.awaitingMotion(1_000, 1_050, 0, 225, 200));
		assertFalse(TakeoffChargeGate.awaitingMotion(0, 1_050, 0, 150, 200));
	}

	@Test
	void unansweredTakeoffReleaseNeedsAPositiveMotionResponse() {
		assertFalse(TakeoffChargeGate.responseTimedOut(1_000, 1_449, 0.0));
		assertTrue(TakeoffChargeGate.responseTimedOut(1_000, 1_450, 0.0));
		assertFalse(TakeoffChargeGate.responseTimedOut(1_000, 1_450, 3.0));
		assertFalse(TakeoffChargeGate.responseTimedOut(0, 5_000, 0.0));
	}
}
