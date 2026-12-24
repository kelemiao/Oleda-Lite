package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 起飞步行段下落保护的判定与算式(纯逻辑)。 */
class TakeoffWalkFallGuardTest {

	@Test
	void theElytraOnTheChestMustBeRealAndNotBroken() {
		// 无限落差只在有鞘翅兜底时才开:胸甲不是鞘翅,或者已经磨到 5% 红线以内,都不开
		assertTrue(TakeoffWalkFallGuard.usableElytra(true, 432, 0));
		assertTrue(TakeoffWalkFallGuard.usableElytra(true, 432, 410));
		assertFalse(TakeoffWalkFallGuard.usableElytra(true, 432, 411));
		assertFalse(TakeoffWalkFallGuard.usableElytra(false, 432, 0));
		assertTrue(TakeoffWalkFallGuard.usableElytra(true, 0, 0));
	}

	@Test
	void theElytraOpensOnlyOnARealFall() {
		assertTrue(TakeoffWalkFallGuard.shouldOpenElytra(-0.61, 3.5));
		assertFalse(TakeoffWalkFallGuard.shouldOpenElytra(-0.6, 3.5));
		assertFalse(TakeoffWalkFallGuard.shouldOpenElytra(-0.61, 3.0));
		assertFalse(TakeoffWalkFallGuard.shouldOpenElytra(0.2, 9.0));
	}

	@Test
	void theGlideHeadsForTheSpotWithinBothSpeedCaps() {
		double[] far = TakeoffWalkFallGuard.glideVelocity(30, 40, 2.5);
		assertEquals(-2.5, far[1], 1e-9);
		assertEquals(3.0, Math.hypot(far[0], far[2]), 1e-9);
        assertEquals(0, Math.toDegrees(Math.atan2(-far[0], far[2])) - TakeoffWalkFallGuard.yawTowards(30, 40), 1e-4);
		double[] near = TakeoffWalkFallGuard.glideVelocity(1, 0, 3.5);
		assertEquals(0.12, near[0], 1e-9);
		assertEquals(-3.5, near[1], 1e-9);
		assertEquals(0.0, TakeoffWalkFallGuard.glideVelocity(0, 0, 3.5)[0], 1e-9);
	}
}
