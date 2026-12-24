package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DismountPolicyTest {

	@Test
	void waitsForDismountThenContinuesOrTimesOut() {
		assertEquals(DismountPolicy.Decision.WAITING, DismountPolicy.decision(true, 4_999L, 0L));
		assertEquals(DismountPolicy.Decision.CONTINUE, DismountPolicy.decision(false, 5_001L, 0L));
		assertEquals(DismountPolicy.Decision.TIMEOUT, DismountPolicy.decision(true, 5_001L, 0L));
	}

	@Test
	void retriesShiftOnlyAfterTheThrottleInterval() {
		assertFalse(DismountPolicy.shouldRequestShift(499L, 0L));
		assertTrue(DismountPolicy.shouldRequestShift(500L, 0L));
	}
}
