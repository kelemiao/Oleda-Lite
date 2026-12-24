package cn.oleda.find.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmfLandingLeaseTest {

	@Test
	void holdsForTheWholeFlightThenTenStableLandingTicks() {
		EmfLandingLease lease = new EmfLandingLease(10);

		assertTrue(lease.update(false, true, true, false));
		assertTrue(lease.held());

		for (int tick = 0; tick < 9; tick++) {
			assertTrue(lease.update(false, false, true, true));
		}
		assertFalse(lease.update(false, false, true, true));
		assertFalse(lease.held());
	}

	@Test
	void unstableLandingRestartsTheStableWindow() {
		EmfLandingLease lease = new EmfLandingLease(3);
		lease.update(false, true, true, false);

		assertTrue(lease.update(false, false, true, true));
		assertTrue(lease.update(false, false, true, true));
		assertTrue(lease.update(false, false, true, false));
		assertTrue(lease.update(false, false, true, true));
		assertTrue(lease.update(false, false, true, true));
		assertFalse(lease.update(false, false, true, true));
	}

	@Test
	void doesNotAcquireWithoutPinOrFlight() {
		EmfLandingLease lease = new EmfLandingLease(10);

		assertFalse(lease.update(false, false, true, false));
		assertFalse(lease.update(false, false, true, true));
		assertFalse(lease.held());
	}

	@Test
	void worldLeaveAndCameraHandoffResetSafely() {
		EmfLandingLease lease = new EmfLandingLease(10);
		lease.update(false, true, true, false);
		assertFalse(lease.update(false, true, false, false));
		assertFalse(lease.held());

		lease.update(false, true, true, false);
		lease.reset();
		assertFalse(lease.held());
	}

	@Test
	void waitsForThirdPersonBeforePublishingTheLazyEmfModel() {
		assertTrue(EmfPinnedModelGuard.shouldWaitForVisibleCamera(
				true, true, false, false, false, true));
		assertFalse(EmfPinnedModelGuard.shouldWaitForVisibleCamera(
				true, true, false, false, false, false));
		assertFalse(EmfPinnedModelGuard.shouldWaitForVisibleCamera(
				true, true, true, false, false, true));
		assertFalse(EmfPinnedModelGuard.shouldWaitForVisibleCamera(
				false, true, false, false, false, true));
	}
}
