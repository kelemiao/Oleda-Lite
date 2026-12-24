package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 纯逻辑单测:起飞扫描常量 + 应急阈值(与 bot elytra-pilot 参数一致性回归)。 */
class LocalFlightLogicTest {

	@Test
	void fallbackPresetKeepsCruiseAltitudes() {
		// 默认参数提供巡航高度，服务器可覆盖对应字段。
		// 2026-12-16:主世界 650、下界 400、末地 400。
		assertEquals(400, (int) FlightParams.defaults().cruiseYNether);
		assertEquals(650, (int) FlightParams.defaults().cruiseYOverworld);
		assertEquals(400, (int) FlightParams.defaults().cruiseYEnd);
	}

	@Test
	void cruiseAltitudeSelectsByDimension() {
		FlightParams p = FlightParams.fromJson(new com.google.gson.JsonObject());
		p.cruiseYOverworld = 651;
		p.cruiseYNether = 399;
		p.cruiseYEnd = 397;
		assertEquals(651, FlightController.cruiseYForDimension(p, "overworld"));
		assertEquals(399, FlightController.cruiseYForDimension(p, "the_nether"));
		assertEquals(397, FlightController.cruiseYForDimension(p, "the_end"));
	}

	@Test
    void fallbackPresetKeepsRiptideChargeGate() {
        // 服务端 releaseUsing 结算要求 ≥10 tick(500ms)——任何档位都不许低于这个门
        assertTrue(FlightParams.defaults().riptideHoldMs >= 500);
        assertEquals(0, (int) FlightParams.defaults().riptideGapMs);
        // Lite：内置档是线上 r27 档 —— 800ms 踢间隔（节拍由 970–1070 的人形抖动给出）。
        assertEquals(800, (int) FlightParams.defaults().cruiseKickIntervalMs);
        assertTrue(FlightParams.defaults().kickCoastMs >= 250);
    }

	@Test
    void fallbackPresetUsesTheR27FireworkIntervals() {
        // Lite：内置档是线上 r27 档 —— 普通烟花 15s、快档 5s（旧慢档是 20s / 8s）。
        assertEquals(15000, (int) FlightParams.defaults().fireworkIntervalMs);
        assertEquals(5000, (int) FlightParams.defaults().fireworkIntervalFastMs);
    }

	@Test
	void durabilityRedLineIsFivePercent() {
		assertEquals(0.05, GearCheck.DURABILITY_MIN_PCT, 1e-9);
		assertEquals(0.05, GearCheck.ELYTRA_DURABILITY_MIN_PCT, 1e-9);
	}

	@Test
	void fireworkCoverageMatchesBot() {
		assertEquals(1800, GearCheck.FIREWORK_COVERAGE_BLOCKS);
		// 1000m → ceil(1000/1800*1.15)=1 发;20000m → ceil(20000/1800*1.15)=13 发
		assertEquals(1, (int) Math.ceil(1000 / (double) GearCheck.FIREWORK_COVERAGE_BLOCKS * GearCheck.FIREWORK_MARGIN));
		assertEquals(13, (int) Math.ceil(20000 / (double) GearCheck.FIREWORK_COVERAGE_BLOCKS * GearCheck.FIREWORK_MARGIN));
	}

	@Test
	void fireworkEmergencyThresholdIsFive() {
		assertEquals(5, GearCheck.FIREWORK_EMERGENCY_THRESHOLD);
	}

	@Test
	void platformScanRadiiEscalate() {
		List<Integer> radii = java.util.Arrays.stream(FlightController.PLATFORM_SCAN_RADII)
				.boxed().toList();
		assertEquals(List.of(16, 64, 128), radii);
	}

	@Test
	void stallThresholdsMatchBot() {
		// 实测(2026-09-13):纯激流中位 211 m/s / 峰值 317 m/s,远高于 15,不会误杀正常巡航。
		assertEquals(15, FlightController.STALL_MPS_RIPTIDE, 1e-9);
		// 烟花巡航实测约 30 m/s(2026-10-21 用户实机)。阈值必须低于典型巡航值,
		// 否则纯烟花飞行必被中断(旧值 40 的 bug)。
		assertEquals(18, FlightController.STALL_MPS_FIREWORK, 1e-9);
		assertTrue(FlightController.STALL_MPS_FIREWORK < 30.0,
				"烟花停滞阈值必须低于实测巡航均速 30 m/s");
	}

	@Test
	void takeoffScanConstantsMatchBot() {
		assertEquals(96, TakeoffScan.RADIUS);
		assertEquals(400, TakeoffScan.CLEARANCE);
		// 2026-12-20 主人同意从 bot 的 20000 提上来(平地上 96 格半径的方框就有 193×193 个可站格),与落地扫描的 OBFS_NODE_CAP 同值
		assertEquals(60000, TakeoffScan.NODE_CAP);
		assertEquals(600, TakeoffScan.TIME_BUDGET_MS);
	}

	@Test
	void homeTakeoffFailureFallsBackOnlyAfterTheRetryWindow() {
		assertFalse(LocalFlightManager.shouldMarkHomeUnusable(
				true, true, true, 5_999L, 6_000L));
		assertTrue(LocalFlightManager.shouldMarkHomeUnusable(
				true, true, true, 6_000L, 6_000L));
		assertFalse(LocalFlightManager.shouldMarkHomeUnusable(
				false, true, true, 6_000L, 6_000L));
		assertFalse(LocalFlightManager.shouldMarkHomeUnusable(
				true, false, true, 6_000L, 6_000L));
		assertFalse(LocalFlightManager.shouldMarkHomeUnusable(
				true, true, false, 6_000L, 6_000L));
	}
}
