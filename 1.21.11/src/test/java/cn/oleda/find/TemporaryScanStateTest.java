package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class TemporaryScanStateTest {

	private static long now;

	@Test
	void oneShotScanExpiresWithItsLines() {
		TemporaryScanState state = new TemporaryScanState(() -> now);
		state.showTemporary(List.of(new TemporaryScanState.Point("scan:a", 1, 64, 2, "A", "A")), 5_000L);

		now += 4_999L;
		assertFalse(state.expireIfNeeded());
		assertEquals(1, state.points().size());

		now++;
		assertTrue(state.expireIfNeeded());
		assertTrue(state.points().isEmpty());
	}

	@Test
	void liveScanReplacesPointsAndClearsOnRelease() {
		TemporaryScanState state = new TemporaryScanState(() -> now);
		state.showLive(List.of(new TemporaryScanState.Point("scan:a", 1, 64, 2, "A", "A")));
		state.showLive(List.of(new TemporaryScanState.Point("scan:b", 3, 64, 4, "B", "B")));

		now += 60_000L;
		assertFalse(state.expireIfNeeded());
		assertEquals("scan:b", state.points().getFirst().id());
		assertTrue(state.clear());
		assertTrue(state.points().isEmpty());
	}
}
