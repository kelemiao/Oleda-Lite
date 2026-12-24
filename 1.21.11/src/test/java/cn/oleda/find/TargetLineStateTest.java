package cn.oleda.find.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;

class TargetLineStateTest {

	private static long now = 1_000;

	private static long clock() {
		return now;
	}

	@Test
	void markIsPersistentAndReplacedByNewerMark() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		state.setMark(new Vec3(1, 2, 3));
		state.purgeExpired();
		assertEquals(1, state.activePoints().size());
		assertTrue(state.activePoints().getFirst().persistent());

		state.setMark(new Vec3(4, 5, 6));
		assertEquals(1, state.activePoints().size());
		assertEquals(new Vec3(4, 5, 6), state.activePoints().getFirst().pos());
	}

	@Test
	void clearMarksRemovesOnlyPersistentLines() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		state.setMark(new Vec3(1, 1, 1));
		state.addTemporary(List.of(new Vec3(2, 2, 2)), 5_000);
		now += 1_000;

		state.clearMarks();
		List<TargetLineState.RenderPoint> active = state.activePoints();
		assertEquals(1, active.size());
		assertTrue(!active.getFirst().persistent());
	}

	@Test
	void temporaryExpiresAfterDuration() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		state.addTemporary(List.of(new Vec3(1, 64, 1)), 5_000);

		now += 4_999;
		assertEquals(1, state.activePoints().size());

		now += 1;
		assertTrue(state.activePoints().isEmpty());
	}

	@Test
	void temporaryFadesInLastSecond() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		state.addTemporary(List.of(new Vec3(1, 64, 1)), 5_000);

		now += 3_000;
		assertEquals(1.0f, state.activePoints().getFirst().alpha(), 0.0001f);

		now += 1_500;
		float expected = 500.0f / 1_000.0f;
		assertEquals(expected, state.activePoints().getFirst().alpha(), 0.0001f);
	}

	@Test
	void arrivalWithinRadiusClearsMarkAndReports() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		state.setMark(new Vec3(100, 64, 100));

		assertTrue(!state.consumeMarkWithin(10.0, new Vec3(50, 64, 50)));
		assertEquals(1, state.activePoints().size());

		assertTrue(state.consumeMarkWithin(10.0, new Vec3(95, 68, 98)));
		assertTrue(state.activePoints().isEmpty());
	}

	@Test
	void arrivalCheckOnEmptyMarksIsFalse() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		assertTrue(!state.consumeMarkWithin(10.0, new Vec3(0, 0, 0)));
	}

	@Test
	void liveScanPointsAreReplacedAndClearedWithoutAffectingMarks() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		state.setMark(new Vec3(10, 64, 10));
		state.addTemporary(List.of(new Vec3(20, 64, 20)), 5_000);
		state.setLivePoints(List.of(new Vec3(30, 64, 30), new Vec3(31, 64, 31)));
		assertEquals(4, state.activePoints().size());

		state.setLivePoints(List.of(new Vec3(40, 64, 40)));
		assertEquals(3, state.activePoints().size());
		state.clearLivePoints();
		assertEquals(2, state.activePoints().size());
		assertTrue(state.activePoints().getFirst().persistent());
	}

	@Test
	void unchangedStateReusesThePointListInsteadOfRebuildingIt() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		state.setMark(new Vec3(1, 2, 3));
		state.setLivePoints(List.of(new Vec3(5, 5, 5)));
		state.addTemporary(List.of(new Vec3(9, 9, 9)), 5_000);
		List<TargetLineState.RenderPoint> first = state.activePoints();
		now += 500;
		assertSame(first, state.activePoints());            // nothing changed and the fade has not started

		now += 500_000;                                      // the temporary line expired: rebuilt
		assertNotSame(first, state.activePoints());
		assertEquals(2, state.activePoints().size());
		state.clearLivePoints();
		assertEquals(1, state.activePoints().size());
		assertTrue(state.consumeMarkWithin(1.0, new Vec3(1, 2, 3)));
		assertTrue(state.activePoints().isEmpty());
	}

	@Test
	void fadeStillFollowsTheClockWhileTheListIsBeingReused() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		state.addTemporary(List.of(new Vec3(1, 64, 1)), 5_000);
		List<TargetLineState.RenderPoint> flat = state.activePoints();
		assertEquals(1.0f, flat.getFirst().alpha(), 0.0001f);

		now += 4_500;
		List<TargetLineState.RenderPoint> fading = state.activePoints();
		assertNotSame(flat, fading);
		assertEquals(500.0f / 1_000.0f, fading.getFirst().alpha(), 0.0001f);
		now += 250;
		assertEquals(250.0f / 1_000.0f, state.activePoints().getFirst().alpha(), 0.0001f);
	}

	@Test
	void multipleTempsExpireIndependently() {
		TargetLineState state = new TargetLineState(TargetLineStateTest::clock);
		state.addTemporary(List.of(new Vec3(1, 1, 1)), 2_000);
		now += 1_000;
		state.addTemporary(List.of(new Vec3(2, 2, 2)), 2_000);

		assertEquals(2, state.activePoints().size());

		now += 1_000;
		List<TargetLineState.RenderPoint> active = state.activePoints();
		assertEquals(1, active.size());
		assertEquals(new Vec3(2, 2, 2), active.getFirst().pos());
	}
}
