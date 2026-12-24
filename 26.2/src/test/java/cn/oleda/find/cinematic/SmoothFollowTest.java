package cn.oleda.find.cinematic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 进度条的平滑跟随:目标是真实进度,非线性只发生在跟随里(2026-12-13 用户口径)。 */
class SmoothFollowTest {
	private static final double FPS = 1 / 60.0;

	/** 一趟 120 秒的长途航班:目标每秒走 1/120,匀速。 */
	private static double ramp(double t) {
		return Math.min(1, Math.max(0, t / 120.0));
	}

	@Test
	void startsOnTheTargetAndStaysThere() {
		SmoothFollow follow = new SmoothFollow(SmoothFollow.DEFAULT_RATE);
		assertEquals(0.3, follow.update(0.3, FPS), "第一帧直接落在目标上,不从零滑过来");
		for (int i = 0; i < 120; i++) assertEquals(0.3, follow.update(0.3, FPS), "目标不动,条也不动");
		assertEquals(0.3, follow.value());
	}

	@Test
	void constantSpeedFlightIsShownAtItsOwnSpeedAfterTheRamp() {
		SmoothFollow follow = new SmoothFollow(SmoothFollow.DEFAULT_RATE);
		assertEquals(0, follow.update(ramp(0), FPS));
		double at03 = 0, at40 = 0, at50 = 0;
		for (int frame = 1; frame <= 120 * 60; frame++) {
			double t = frame * FPS;
			double value = follow.update(ramp(t), FPS);
			assertTrue(value >= 0 && value <= ramp(t) + 1e-9, "不过冲:" + value);
			if (frame == 18) at03 = value;
			if (frame == 2400) at40 = value;
			if (frame == 3000) at50 = value;
		}
		// 起步:速度从零沿 S 形爬起来,0.3 秒时走的距离明显少于目标。长途每帧只走万分之一多点,
		// 按差距贴目标的老规则会把它一帧一帧拽到目标上,条就没有跟随了。
		assertTrue(at03 < 0.6 * ramp(0.3), "起步阶段应该落后于目标:" + at03);
		// 巡航:40 到 50 秒之间条走的距离 = 目标走的距离。匀速飞行时条也匀速,不套缓动曲线。
		assertEquals(10 / 120.0, at50 - at40, 0.002, "巡航段的速度就是目标速度");
		// 到站:目标停在 1,条平滑停住,不过冲,一秒半内贴齐。
		for (int frame = 1; frame <= 90; frame++) {
			assertTrue(follow.update(1, FPS) <= 1, "到站后不过冲");
		}
		assertEquals(1, follow.value(), 1e-9, "到站后贴齐");
	}

	@Test
	void stepTargetIsFollowedSmoothlyWithoutOvershoot() {
		SmoothFollow follow = new SmoothFollow(SmoothFollow.DEFAULT_RATE);
		assertEquals(0, follow.update(0, FPS));
		double previous = 0;
		for (int frame = 1; frame <= 90; frame++) {
			double value = follow.update(1, FPS);
			assertTrue(value >= previous, "单调不减:" + value);
			previous = value;
			if (frame == 18) assertTrue(value > 0.65 && value < 0.85, "0.3 秒约四分之三:" + value);
			if (frame == 36) assertTrue(value > 0.93, "0.6 秒基本到位:" + value);
		}
		assertEquals(1, follow.value(), 1e-9, "1.5 秒后贴到目标");
	}

	@Test
	void aRestingTargetIsReachedExactly() {
		SmoothFollow follow = new SmoothFollow(SmoothFollow.DEFAULT_RATE);
		follow.update(0, FPS);
		for (int frame = 1; frame <= 90; frame++) follow.update(0.5, FPS);
		assertEquals(0.5, follow.value(), "目标停住后差距小到看不见就贴上去,不在末尾爬行");
	}

	@Test
	void badDeltasAreIgnoredAndLongOnesAreClamped() {
		SmoothFollow follow = new SmoothFollow(SmoothFollow.DEFAULT_RATE);
		follow.update(0, FPS);
		assertEquals(0, follow.update(1, 0), "dt = 0 不动");
		assertEquals(0, follow.update(1, -FPS), "负 dt 不动");
		assertEquals(0, follow.update(1, Double.NaN), "NaN 不动");
		double jumped = follow.update(1, 30);   // 卡了 30 秒才画下一帧
		SmoothFollow clamped = new SmoothFollow(SmoothFollow.DEFAULT_RATE);
		clamped.update(0, FPS);
		assertEquals(clamped.update(1, 0.1), jumped, 1e-12, "过长的一帧按 0.1 秒算");
	}

	@Test
	void resetStartsFreshOnTheNextTarget() {
		SmoothFollow follow = new SmoothFollow(SmoothFollow.DEFAULT_RATE);
		follow.update(1, FPS);
		assertEquals(1, follow.value());
		follow.reset();
		assertTrue(Double.isNaN(follow.value()));
		assertEquals(0, follow.update(0, 0), "新航班第一帧直接落在目标上,不从上一班的值滑回来");
	}
}
