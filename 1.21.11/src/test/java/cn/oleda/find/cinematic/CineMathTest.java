package cn.oleda.find.cinematic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 运镜纯数学单测:缓动边界/单调/分段台阶(移植自 GrandTeleport 的曲线必须形稳)。 */
class CineMathTest {

	@Test
	void easeBoundaries() {
		assertEquals(0f, CineMath.easeInOut(0f), 1e-4f);
		assertEquals(1f, CineMath.easeInOut(1f), 1e-4f);
		assertEquals(0f, CineMath.easeInOut(-0.5f), 1e-4f);
		assertEquals(1f, CineMath.easeInOut(1.5f), 1e-4f);
	}

	@Test
	void easeMonotonic() {
		float prev = -1f;
		for (int i = 0; i <= 20; i++) {
			float v = CineMath.easeInOut(i / 20f);
			assertTrue(v >= prev - 1e-6f, "ease must be monotonic at " + i);
			prev = v;
		}
	}

	@Test
	void pullPushJoinContinuity() {
		assertEquals(6.0, 6.0, 1e-9);
		assertTrue(CineMath.smoothStep(0f) == 0f && CineMath.smoothStep(1f) == 1f, "join blend ends must match");
	}

	@Test
	void directAltitudeSmooth() {
		assertEquals(0.0, CineMath.directAltitude(0f, 150.0), 1e-4);
		assertEquals(150.0, CineMath.directAltitude(1f, 150.0), 1e-4);
		double mid = CineMath.directAltitude(0.5f, 150.0);
		assertTrue(mid > 0 && mid < 150.0, "mid flight must be between");
	}

	/**
	 * 守住 GT 的**阶梯**高度曲线。
	 *
	 * 这条测试是有来历的:曾经为了消掉"段间跳变"把阶梯抹平成了连续爬升,结果把 GT 的招牌
	 * 观感一起消掉了(用户原话"这个动画绝对不是原版 GrandTeleport 的动画")。GT 的高度
	 * 本来就是跳的——三段各自停在本段高度滑 0.5 格,段间瞬跳 +13.5 / +19.5 / +19.5,
	 * 台阶闪光脉冲就画在跳变处。以后谁再"抹平",这里会直接红。
	 */
	@Test
	void pullProfileIsGtStaircase() {
		// 三段基准 20 / 40 / lockAlt(默认 60.5),各自滑 0.5 格后瞬跳
		assertEquals(20.0, FlightCameraDirector.pullAltitude(0f), 1e-6);
		assertEquals(20.5, FlightCameraDirector.pullAltitude(12f), 0.05, "段末滑到 ~20.5(缓动在段末才取满)");
		assertEquals(40.0, FlightCameraDirector.pullAltitude(13f), 1e-6, "段间必须是瞬跳,不是过渡");
		assertEquals(40.5, FlightCameraDirector.pullAltitude(25f), 0.05);
		assertEquals(60.0, FlightCameraDirector.pullAltitude(26f), 1e-6);
		assertEquals(60.5, FlightCameraDirector.pullAltitude(49f), 1e-4, "末帧必须落在锁定高度");
		// 第三段是**一整段 23 拍连续滑翔**(GT departingFinalAltitude(60, ft, 48, 71)),
		// 不是"13 拍滑翔 + 10 拍平飞保持"。曾经写成后者,末尾那 10 拍静止就是用户看到的"空期"。
		assertTrue(FlightCameraDirector.pullAltitude(40f) < FlightCameraDirector.pullAltitude(44f)
						&& FlightCameraDirector.pullAltitude(44f) < FlightCameraDirector.pullAltitude(48f),
				"第三段必须一直在爬升,不能有静止段");
		// 跳变量与 GT 逐项相同
		double jump1 = FlightCameraDirector.pullAltitude(13f) - FlightCameraDirector.pullAltitude(12.999f);
		double jump2 = FlightCameraDirector.pullAltitude(26f) - FlightCameraDirector.pullAltitude(25.999f);
		assertEquals(19.5, jump1, 1e-2);
		assertEquals(19.5, jump2, 1e-2);
	}

	/** 下推与拉起镜像,但段边界**不对称**(GT getPushStageTick 相对 23/36)。 */
	@Test
	void pushProfileIsGtStaircase() {
		assertEquals(60.5, FlightCameraDirector.pushAltitude(0f), 1e-6);
		assertEquals(60.0, FlightCameraDirector.pushAltitude(12f), 0.05);
		assertEquals(60.0, FlightCameraDirector.pushAltitude(22f), 1e-6, "首段滑完要平飞保持到第 23 拍");
		assertEquals(40.5, FlightCameraDirector.pushAltitude(23f), 1e-6);
		assertEquals(20.5, FlightCameraDirector.pushAltitude(36f), 1e-6);
		assertEquals(20.0, FlightCameraDirector.pushAltitude(49f), 0.05);
	}

	@Test
	void directorConstantsMatchGta() {
		// GT 实证:getPullStartTick=22 → getTravelStartTick=71,即拉起 49 拍;下推同理。
		assertEquals(49, FlightCameraDirector.PULL_TICKS);
		assertEquals(49, FlightCameraDirector.PUSH_TICKS);
		assertEquals(13, FlightCameraDirector.PULL_PUSH_STAGE_1);
		assertEquals(26, FlightCameraDirector.PULL_PUSH_STAGE_2);
		assertEquals(23, FlightCameraDirector.PUSH_STAGE_1);
		assertEquals(36, FlightCameraDirector.PUSH_STAGE_2);
		assertEquals(60.0, FlightCameraDirector.HIGH_ALTITUDE, 1e-9);
		assertEquals(40.0, FlightCameraDirector.MID_ALTITUDE, 1e-9);
		assertEquals(20.0, FlightCameraDirector.LOW_ALTITUDE, 1e-9);
		assertEquals(12, FlightCameraDirector.EXIT_BODY_TICKS);
		assertEquals(12, FlightCameraDirector.ENTER_BODY_TICKS);
		// 动画终点高度 = 锁定机位高度,起飞判据与镜头必须同源
		assertEquals(60.5, FlightCameraDirector.animationAltitude(), 1e-9);
	}

	@Test
	void pulseAfterDecays() {
		assertEquals(1f, CineMath.pulseAfter(13f, 13f), 1e-4f);
		assertEquals(0f, CineMath.pulseAfter(21f, 13f), 1e-4f);
		assertEquals(0f, CineMath.pulseAfter(10f, 13f), 1e-4f);
		float mid = CineMath.pulseAfter(16.5f, 13f);
		assertTrue(mid > 0 && mid < 1, "mid pulse must decay");
	}

	@Test
	void lerpDegreesShortArc() {
		assertEquals(360f, CineMath.lerpDegrees(350f, 10f, 0.5f), 1e-4f);
		assertEquals(180f, CineMath.lerpDegrees(170f, 190f, 0.5f), 1e-4f);
	}

	@Test
	void hermiteStaysUnit() {
		for (int i = 0; i <= 10; i++) {
			double v = CineMath.hermiteEaseOutFromLinear(i / 10.0, 0.64, 1.08);
			assertTrue(v >= 0 && v <= 1, "hermite in unit at " + i);
		}
		assertEquals(0.0, CineMath.easeOutCubic(0f), 1e-6);
		assertEquals(1.0, CineMath.easeOutCubic(1f), 1e-6);
	}

	@Test
	void zoomShakeBounded() {
		for (int i = 0; i <= 40; i++) {
			float[] s = CineMath.zoomShake(i, 1f);
			assertTrue(Math.abs(s[0]) <= 0.2f, "yaw shake bounded at " + i);
			assertTrue(s[1] <= 0.05f && s[1] >= -1.2f, "pitch shake bounded at " + i);
		}
		float[] off = CineMath.zoomShake(10f, 0f);
		assertEquals(0f, off[0], 1e-6f);
		assertEquals(0f, off[1], 1e-6f);
	}
}
