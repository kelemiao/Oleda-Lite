package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TakeoffUseHandoffTest {
	@Test
	void offhandFoodIsReleasedThenWeWaitForUsingToClearBeforeStarting() {
		TakeoffUseHandoff handoff = new TakeoffUseHandoff();
		long now = 1_000L;

		assertEquals(TakeoffUseHandoff.Decision.RELEASE_AND_WAIT,
				handoff.decide(TakeoffUseHandoff.ObservedUse.OTHER, now));
		assertTrue(TakeoffUseHandoff.keepsVanillaUseBlocked(
				TakeoffUseHandoff.Decision.RELEASE_AND_WAIT));

		assertEquals(TakeoffUseHandoff.Decision.WAIT_FOR_CLEAR,
				handoff.decide(TakeoffUseHandoff.ObservedUse.OTHER, now + 20L));
		assertEquals(TakeoffUseHandoff.Decision.WAIT_FOR_CLEAR,
				handoff.decide(TakeoffUseHandoff.ObservedUse.NONE, now + 50L));
		assertEquals(TakeoffUseHandoff.Decision.START_MAINHAND_TRIDENT,
				handoff.decide(TakeoffUseHandoff.ObservedUse.NONE,
						now + TakeoffUseHandoff.RELEASE_SETTLE_MS));
		assertFalse(TakeoffUseHandoff.keepsVanillaUseBlocked(
				TakeoffUseHandoff.Decision.START_MAINHAND_TRIDENT));
	}

	@Test
	void unrelatedUseIsAlsoReleasedInsteadOfBeingIgnoredForever() {
		TakeoffUseHandoff handoff = new TakeoffUseHandoff();

		assertEquals(TakeoffUseHandoff.Decision.RELEASE_AND_WAIT,
				handoff.decide(TakeoffUseHandoff.ObservedUse.OTHER, 2_000L));
		assertEquals(TakeoffUseHandoff.Decision.RELEASE_AND_WAIT,
				handoff.decide(TakeoffUseHandoff.ObservedUse.OTHER, 2_100L));
		assertEquals(2, handoff.releases());
	}

	@Test
	void aRealMainHandTridentChargeIsAdoptedWithoutReleasingIt() {
		TakeoffUseHandoff handoff = new TakeoffUseHandoff();

		assertEquals(TakeoffUseHandoff.Decision.ADOPT_MAINHAND_TRIDENT,
				handoff.decide(TakeoffUseHandoff.ObservedUse.MAINHAND_TRIDENT, 3_000L));
		assertFalse(TakeoffUseHandoff.keepsVanillaUseBlocked(
				TakeoffUseHandoff.Decision.ADOPT_MAINHAND_TRIDENT));
		assertEquals(TakeoffUseHandoff.Decision.START_MAINHAND_TRIDENT,
				handoff.decide(TakeoffUseHandoff.ObservedUse.NONE, 3_001L));
	}

	@Test
	void explicitReleaseCoversAStaleServerUseWhenTheLocalLatchIsAlreadyClear() {
		TakeoffUseHandoff handoff = new TakeoffUseHandoff();

		handoff.noteExplicitRelease(4_000L);
		assertEquals(TakeoffUseHandoff.Decision.WAIT_FOR_CLEAR,
				handoff.decide(TakeoffUseHandoff.ObservedUse.NONE, 4_020L));
		assertEquals(TakeoffUseHandoff.Decision.START_MAINHAND_TRIDENT,
				handoff.decide(TakeoffUseHandoff.ObservedUse.NONE,
						4_000L + TakeoffUseHandoff.RELEASE_SETTLE_MS));
	}
}
