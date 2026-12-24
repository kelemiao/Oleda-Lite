package cn.oleda.find.config;

import java.nio.file.Path;

import cn.oleda.find.FindConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 「合并控件」映射单测:到达执行方式二选一 + 飞行画面模式四档(纯函数,与渲染无关)。 */
class SettingModesTest {

	private static FindConfig fresh() {
		return new FindConfig(Path.of("build", "tmp-test"));
	}

	@Test
	void arrivalModeRoundTrip() {
		FindConfig c = fresh();
		SettingModes.applyArrivalMode(c, SettingModes.ARRIVAL_AUTO);
		assertTrue(c.fastArrivalAutoSelect);
		assertFalse(c.fastArrivalLocalRun);
		assertEquals(SettingModes.ARRIVAL_AUTO, SettingModes.arrivalMode(c));

		SettingModes.applyArrivalMode(c, SettingModes.ARRIVAL_BOT);
		assertTrue(c.fastArrivalEnabled);
		assertFalse(c.fastArrivalLocalRun);
		assertEquals(SettingModes.ARRIVAL_BOT, SettingModes.arrivalMode(c));

		SettingModes.applyArrivalMode(c, SettingModes.ARRIVAL_LOCAL);
		assertEquals(SettingModes.ARRIVAL_LOCAL, SettingModes.arrivalMode(c));
		// 本地档不关主开关:自动同意/HUD/会话注册都靠它(见 SettingModes 类注释)
		assertTrue(c.fastArrivalEnabled);
	}

	@Test
	void fireworkOptionMeansLocalFlightWithFireworksAndIsClearedByTheOtherOptions() {
		// 2026-12-20 主人:「加入以前阉割掉的烟花选项」。
		FindConfig c = fresh();
		SettingModes.applyArrivalMode(c, SettingModes.ARRIVAL_FIREWORK);
		assertTrue(c.fastArrivalEnabled, "烟花飞行也是本地飞行:主开关不关");
		assertTrue(c.fastArrivalLocalRun, "走本地飞行");
		assertFalse(c.fastArrivalAutoSelect, "和「本地飞行」一样是手动指定,不交给自动选择");
		assertEquals(SettingModes.FLIGHT_FIREWORK, c.localFlightMode, "烟花推进");
		assertEquals(SettingModes.ARRIVAL_FIREWORK, SettingModes.arrivalMode(c));
		for (int mode : new int[] {SettingModes.ARRIVAL_AUTO, SettingModes.ARRIVAL_BOT, SettingModes.ARRIVAL_LOCAL}) {
			SettingModes.applyArrivalMode(c, mode);
			assertEquals(SettingModes.FLIGHT_AUTO, c.localFlightMode, "选其它三档要把烟花偏好清掉,档位 " + mode);
			assertEquals(mode, SettingModes.arrivalMode(c), "档位 " + mode);
		}
	}

	@Test
	void otherArrivalOptionsKeepAnExplicitTridentFlightMode() {
		FindConfig c = fresh();
		for (int mode : new int[] {SettingModes.ARRIVAL_AUTO, SettingModes.ARRIVAL_BOT, SettingModes.ARRIVAL_LOCAL}) {
			SettingModes.applyFlightMode(c, SettingModes.FLIGHT_TRIDENT);
			SettingModes.applyArrivalMode(c, mode);
			assertEquals(SettingModes.FLIGHT_TRIDENT, c.localFlightMode,
					"非烟花档应保留 选择飞行模式=三叉戟，档位 " + mode);
		}
		SettingModes.applyArrivalMode(c, SettingModes.ARRIVAL_FIREWORK);
		assertEquals(SettingModes.FLIGHT_FIREWORK, c.localFlightMode, "选烟花档写入烟花推进");
	}

	@Test
	void anOldConfigNeverStartsInFireworkMode() {
		// 没有设置过飞行模式的配置读进来按「自动」处理。
		assertEquals(SettingModes.FLIGHT_AUTO, fresh().localFlightMode);
	}

	@Test
	void flightModeRoundTripAndLabels() {
		FindConfig c = fresh();
		for (int mode : new int[] {SettingModes.FLIGHT_AUTO, SettingModes.FLIGHT_TRIDENT, SettingModes.FLIGHT_FIREWORK}) {
			SettingModes.applyFlightMode(c, mode);
			assertEquals(mode, c.localFlightMode);
			assertEquals(mode, SettingModes.flightMode(c));
		}
		assertEquals("自动", SettingModes.flightModeLabel(SettingModes.FLIGHT_AUTO));
		assertEquals("三叉戟", SettingModes.flightModeLabel(SettingModes.FLIGHT_TRIDENT));
		assertEquals("烟花", SettingModes.flightModeLabel(SettingModes.FLIGHT_FIREWORK));
		SettingModes.applyFlightMode(c, 99);
		assertEquals(SettingModes.FLIGHT_AUTO, SettingModes.flightMode(c), "未知档位按自动");
		assertEquals("自动", SettingModes.flightModeLabel(99));
	}

	@Test
	void arrivalModeSeesOnlyExplicitFireworkAsFireworkFlight() {
		FindConfig c = fresh();
		c.fastArrivalEnabled = true;
		c.fastArrivalAutoSelect = false;
		c.fastArrivalLocalRun = true;
		SettingModes.applyFlightMode(c, SettingModes.FLIGHT_FIREWORK);
		assertEquals(SettingModes.ARRIVAL_FIREWORK, SettingModes.arrivalMode(c));
		SettingModes.applyFlightMode(c, SettingModes.FLIGHT_TRIDENT);
		assertEquals(SettingModes.ARRIVAL_LOCAL, SettingModes.arrivalMode(c), "三叉戟档仍是普通本地飞行");
	}

	@Test
	void arrivalDerivationPrefersLocal() {
		FindConfig c = fresh();
		c.fastArrivalAutoSelect = false;
		c.fastArrivalEnabled = true;
		c.fastArrivalLocalRun = true;
		assertEquals(SettingModes.ARRIVAL_LOCAL, SettingModes.arrivalMode(c));
	}

	@Test
	void freshConfigDefaultsToAutomaticExecutorAndApiEndpoint() {
		FindConfig c = fresh();
		assertTrue(c.fastArrivalAutoSelect);
		assertEquals("https://edge.olela.online/api", c.fastArrivalApiUrl);
		assertEquals(SettingModes.ARRIVAL_AUTO, SettingModes.arrivalMode(c));
	}

	@Test
	void arrivalApplyFixesBothOff() {
		FindConfig c = fresh();
		c.fastArrivalEnabled = false;
		c.fastArrivalLocalRun = false;
		SettingModes.applyArrivalMode(c, SettingModes.arrivalMode(c));
		assertTrue(c.fastArrivalEnabled || c.fastArrivalLocalRun);
	}

	@Test
	void flightVisualModeRoundTrip() {
		FindConfig c = fresh();
		for (int mode = 0; mode <= 3; mode++) {
			SettingModes.applyFlightVisualMode(c, mode);
			assertEquals(mode, SettingModes.flightVisualMode(c), "mode " + mode);
		}
	}

	@Test
	void compactModeDisablesMask() {
		FindConfig c = fresh();
		SettingModes.applyFlightVisualMode(c, SettingModes.VISUAL_COMPACT);
		assertFalse(c.localFullscreenProgress);
		assertFalse(c.localTransitionCamera);
		assertFalse(c.localGtaCamera);
		assertFalse(c.waypointFlightFullscreen);
	}

	@Test
	void cineModesDropWaypointFullscreenOverride() {
		FindConfig c = fresh();
		SettingModes.applyFlightVisualMode(c, SettingModes.VISUAL_CINE);
		assertTrue(c.localTransitionCamera);
		assertFalse(c.localGtaCamera);
		assertFalse(c.waypointFlightFullscreen);

		SettingModes.applyFlightVisualMode(c, SettingModes.VISUAL_CINE_GTA);
		assertTrue(c.localTransitionCamera);
		assertTrue(c.localGtaCamera);
		assertFalse(c.waypointFlightFullscreen);

		SettingModes.applyFlightVisualMode(c, SettingModes.VISUAL_FULLSCREEN);
		assertTrue(c.waypointFlightFullscreen);
	}

	@Test
	void visualDerivationPrefersCine() {
		FindConfig c = fresh();
		c.localFullscreenProgress = false;
		c.localTransitionCamera = true;
		c.localGtaCamera = false;
		assertEquals(SettingModes.VISUAL_CINE, SettingModes.flightVisualMode(c));
	}
}
