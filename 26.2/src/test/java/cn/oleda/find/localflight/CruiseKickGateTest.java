package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CruiseKickGateTest {

	/** 六趟实测的每拍衰减中位数。 */
	private static final double K = CruiseKickGate.DECAY_PER_TICK;
	private static final double MAX = CruiseKickGate.LANDING_MAX_MPS;
	/** 松手到客户端收到速度包之间的拍数。 */
	private static final double LAT = CruiseKickGate.LATENCY_TICKS;
	private static final double KICK = CruiseKickGate.KICK_MPS;

	/** 送达到 hv0 之后让客户端按 K 衰减滑翔 n 拍(每拍喂一次速度)。 */
	private static double glide(CruiseKickGate gate, double hv0, int fromTick, int toTick) {
		double hv = hv0;
		for (int n = fromTick; n <= toTick; n++) {
			hv = hv0 * Math.pow(K, n);
			gate.noteTick(hv);
		}
		return hv;
	}

	/** 水平、俯仰 0 时这一脚的落点。 */
	private static double landing(double estHv) {
		return estHv * Math.pow(K, 1.0 + LAT) + KICK * Math.pow(K, LAT);
	}

	private static boolean release(CruiseKickGate gate, long now, double hv) {
		return gate.allowsRelease(now, hv, 0.0, 0f);
	}

	@Test
	void withoutAnySyncTheEstimateIsTheClientSpeed() {
		CruiseKickGate gate = new CruiseKickGate();
		assertTrue(release(gate, 1_000L, 160.0));          // 160*0.993^3 + 60*0.993^2 = 216.8
		assertFalse(release(gate, 1_050L, 227.0));         // 281.4, just over the 280 cap
		assertEquals(227.0, gate.lastEstimate());
		assertEquals(1L, gate.takeBlockedTicks());
		assertEquals(0L, gate.takeBlockedTicks());
	}

	@Test
	void afterADeliveryTheEstimateFollowsTheClient() {
		CruiseKickGate gate = new CruiseKickGate();
		glide(gate, 400.0, 0, 3);                          // whatever the client did before is irrelevant
		gate.onServerMotion(1_000L, 150.0);
		assertEquals(0, gate.pending());
		assertEquals(148.0, gate.estimate(1_100L, 148.0), 1e-9);
	}

	@Test
	void theGateOpensOnceTheSpeedHasDecayedFarEnough() {
		CruiseKickGate gate = new CruiseKickGate();
		gate.onServerMotion(0L, 320.0);
		int n = 0;
		double hv = 320.0;
		while (n < 200 && landing(hv) > MAX) {
			n++;
			hv = glide(gate, 320.0, n, n);
		}
		assertTrue(n > 0 && n < 200, "the gate never opened");
		assertFalse(release(gate, (n - 1) * 50L, 320.0 * Math.pow(K, n - 1)));
		assertTrue(release(gate, n * 50L, hv));
		assertEquals(landing(hv), gate.lastLanding(), 0.05);
		assertTrue(gate.lastLanding() <= MAX);
	}

	@Test
	void anUnansweredKickCountsTowardsTheServerSpeed() {
		CruiseKickGate gate = new CruiseKickGate();
		gate.onServerMotion(0L, 230.0);
		double hv = glide(gate, 230.0, 1, 41);
		assertTrue(release(gate, 41 * 50L, hv));
		long t0 = 41 * 50L;
		gate.onRelease(t0, hv);
		assertEquals(1, gate.pending());
		assertEquals(hv * K + KICK, gate.estimate(t0 + 50L, hv * K), 1e-6);
		assertFalse(release(gate, t0 + 50L, hv * K));      // the server already carries this kick
		// never answered: the estimate keeps decaying with the client and the gate opens again,
		// with both the old and the new kick still inside the ceiling
		int n = 1;
		while (n < 200 && !release(gate, t0 + n * 50L, hv * Math.pow(K, n))) {
			n++;
		}
		assertTrue(n < 200, "the gate never opened with one unanswered kick");
	}

	@Test
	void aDeliveryClearsThePendingKick() {
		CruiseKickGate gate = new CruiseKickGate();
		gate.onServerMotion(0L, 230.0);
		double hv = glide(gate, 230.0, 1, 40);
		gate.onRelease(40 * 50L, hv);
		gate.onServerMotion(40 * 50L + 60L, 228.8);
		assertEquals(0, gate.pending());
		assertEquals(226.5, gate.estimate(40 * 50L + 200L, 226.5), 1e-9);
	}

	@Test
	void anAnswerThatArrivedBeforeTheKickWasAppliedKeepsItPending() {
		CruiseKickGate gate = new CruiseKickGate();
		gate.onServerMotion(0L, 230.0);
		double hv = glide(gate, 230.0, 1, 40);
		long t0 = 40 * 50L;
		gate.onRelease(t0, hv);
		// a stale packet from an earlier kick lands 20 ms after this release: it cannot contain it
		gate.onServerMotion(t0 + 20L, 240.0);
		assertEquals(1, gate.pending());
		// the kick was booked against the client speed at release (60/0.993) and now decays on its own
		double carried = KICK / K * Math.pow(K, 0.6);
		assertEquals(240.0 + carried, gate.estimate(t0 + 50L, 240.0), 1e-6);
		assertFalse(release(gate, t0 + 50L, 240.0));
	}

	@Test
	void zeroVelocityCorrectionRealignsWithTheClient() {
		CruiseKickGate gate = new CruiseKickGate();
		gate.onServerMotion(0L, 230.0);
		gate.onRelease(1_000L, 200.0);
		gate.onServerCorrection();
		assertEquals(0, gate.pending());
		assertTrue(release(gate, 1_100L, 2.0));
	}

	@Test
	void verticalSpeedAndPitchCountTowardsTheCeiling() {
		CruiseKickGate gate = new CruiseKickGate();
		assertTrue(release(gate, 1_000L, 169.0));                    // 169*0.993^3 + 60*0.993^2 = 224.6
		assertTrue(release(gate, 1_050L, 173.0));                    // 228.6
		assertFalse(release(gate, 1_100L, 227.0));                   // 281.4, just over the 280 cap
		assertTrue(gate.allowsRelease(1_150L, 169.0, 40.0, 0f));     // hypot(224.6, 40) = 228.2
		assertFalse(gate.allowsRelease(1_200L, 225.0, 30.0, 0f));    // hypot(279.5, 30) = 281.1
		// looking up: less horizontal push, but the upward part counts in 3D
		assertTrue(gate.allowsRelease(1_250L, 169.0, 0.0, -20f));    // hypot(221.1, 20.2) = 222.0
		assertTrue(gate.allowsRelease(1_300L, 169.0, 0.0, 20f));     // hypot(221.1, -20.2) = 222.0
	}

	@Test
	void allowsStartLooksAheadByTheLead() {
		CruiseKickGate gate = new CruiseKickGate();
		gate.onServerMotion(0L, 320.0);
		double early = glide(gate, 320.0, 1, 8);                     // 302.5
		assertFalse(gate.allowsStart(8 * 50L, early, 0.0, 1_200L));  // 302.5*0.993^24 = 255.3 -> 309.1
		double late = glide(gate, 320.0, 1, 26);                     // 266.7
		assertTrue(gate.allowsStart(26 * 50L, late, 0.0, 1_200L));   // 266.7*0.993^24 = 225.2 -> 279.6
	}

	@Test
	void theGateLearnsTheGapBetweenItsPredictionAndTheRealHandover() {
		CruiseKickGate gate = new CruiseKickGate();
		gate.onServerMotion(0L, 300.0);
		assertTrue(release(gate, 2_000L, 200.0));         // 255.0, inside the 280 cap
		double predicted = gate.lastLanding();
		gate.onRelease(2_000L, 200.0);
		gate.onServerMotion(2_100L, predicted + 4.0);     // the real handover came 4 m/s higher
		assertEquals(2.0, gate.bias(), 1e-9);             // half the residual
		assertFalse(release(gate, 2_200L, 225.0));        // 279.5 + 2 -> 281.5, over the cap
		assertTrue(release(gate, 2_250L, 223.0));         // 277.5 + 2 -> 279.5, inside
	}

	@Test
	void aStalePacketDoesNotTeachTheBias() {
		CruiseKickGate gate = new CruiseKickGate();
		gate.onServerMotion(0L, 300.0);
		assertTrue(release(gate, 2_000L, 200.0));
		gate.onRelease(2_000L, 180.0);
		gate.onServerMotion(2_020L, 400.0);               // 20 ms after the release: cannot contain this kick
		assertEquals(0.0, gate.bias(), 1e-9);
	}

	@Test
	void aClientThatIsNotSlowingDownKeepsTheGateClosed() {
		CruiseKickGate gate = new CruiseKickGate();
		gate.onServerMotion(0L, 250.0);
		for (int n = 1; n <= 10; n++) gate.noteTick(250.0);          // diving: speed holds
		assertFalse(gate.allowsStart(10 * 50L, 250.0, 0.0, 1_200L));
		assertFalse(release(gate, 10 * 50L, 250.0));
	}

	@Test
	void tooManyUnansweredKicksBlockUntilADelivery() {
		CruiseKickGate gate = new CruiseKickGate();
		for (int i = 0; i < 4; i++) gate.onRelease(1_000L * i, 30.0);
		assertFalse(release(gate, 60_000L, 20.0));
		gate.onServerMotion(60_050L, 150.0);
		assertTrue(release(gate, 60_100L, 150.0));
	}
}
