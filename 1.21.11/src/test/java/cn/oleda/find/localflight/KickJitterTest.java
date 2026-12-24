package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

/** 踢节拍/持握人形抖动(1.3.17):区间抽取覆盖、非法区间判关、物理下限、fromJson 缺省推荐值。 */
class KickJitterTest {

	private static FlightParams params(double jMin, double jMax, double hMin, double hMax) {
		JsonObject o = new JsonObject();
		o.addProperty("kickJitterMinMs", jMin);
		o.addProperty("kickJitterMaxMs", jMax);
		o.addProperty("kickHoldJitterMinMs", hMin);
		o.addProperty("kickHoldJitterMaxMs", hMax);
		return FlightParams.fromJson(o);
	}

	@Test
	void intervalDrawsCoverWholeRange() {
		FlightParams p = params(950, 1100, 0, 0);
		Random rng = new Random(42);
		long min = Long.MAX_VALUE, max = Long.MIN_VALUE;
		for (int i = 0; i < 5000; i++) {
			long v = KickJitter.intervalMs(p, rng);
			assertTrue(v >= 950 && v <= 1100, "踢间隔越界: " + v);
			min = Math.min(min, v);
			max = Math.max(max, v);
		}
		// 5000 次抽 151 个可能值,两端必然都到过(固定种子,可复现)
		assertEquals(950, min);
		assertEquals(1100, max);
	}

	@Test
	void holdDrawsCoverWholeRange() {
		FlightParams p = params(0, 0, 600, 700);
		Random rng = new Random(7);
		long min = Long.MAX_VALUE, max = Long.MIN_VALUE;
		for (int i = 0; i < 3000; i++) {
			long v = KickJitter.holdMs(p, rng);
			assertTrue(v >= 600 && v <= 700, "持握越界: " + v);
			min = Math.min(min, v);
			max = Math.max(max, v);
		}
		assertEquals(600, min);
		assertEquals(700, max);
	}

	@Test
	void zeroMeansDisabled() {
		Random rng = new Random(1);
		FlightParams p = params(0, 0, 0, 0);
		assertEquals(0, KickJitter.intervalMs(p, rng));
		assertEquals(0, KickJitter.holdMs(p, rng));
		// Lite：内置档是线上 r27 档，抖动默认就开着（整表见 builtInProfileJitters）。
		builtInProfileJitters(rng);
	}

	private static void builtInProfileJitters(Random rng) {
		FlightParams d = FlightParams.defaults();
		long min = Long.MAX_VALUE, max = Long.MIN_VALUE, holdMin = Long.MAX_VALUE, holdMax = Long.MIN_VALUE;
		for (int i = 0; i < 3000; i++) {
			long v = KickJitter.intervalMs(d, rng);
			long h = KickJitter.holdMs(d, rng);
			assertTrue(v >= 970 && v <= 1070, "内置踢间隔越界: " + v);
			assertTrue(h >= 700 && h <= 800, "内置持握越界: " + h);
			min = Math.min(min, v);
			max = Math.max(max, v);
			holdMin = Math.min(holdMin, h);
			holdMax = Math.max(holdMax, h);
		}
		assertEquals(970, min);
		assertEquals(1070, max);
		assertEquals(700, holdMin);
		assertEquals(800, holdMax);
	}

	@Test
	void invertedOrEqualRangeIsDisabled() {
		Random rng = new Random(1);
		assertEquals(0, KickJitter.intervalMs(params(1000, 850, 0, 0), rng));
		assertEquals(0, KickJitter.intervalMs(params(900, 900, 0, 0), rng));
		assertEquals(0, KickJitter.holdMs(params(0, 0, 700, 600), rng));
	}

	@Test
	void belowPhysicalFloorIsDisabled() {
		Random rng = new Random(1);
		// 踢间隔物理下限 300(与 cruiseKickIntervalMs 的 clamp 同水位)
		assertEquals(0, KickJitter.intervalMs(params(200, 900, 0, 0), rng));
		// 持握物理下限 500(服务端结算门 ≥10 tick=500ms)
		assertEquals(0, KickJitter.holdMs(params(0, 0, 400, 700), rng));
	}

	@Test
	void lookJitterIsSymmetricAndBounded() {
		JsonObject o = new JsonObject();
		o.addProperty("kickLookJitterDeg", 1.5);
		FlightParams p = FlightParams.fromJson(o);
		Random rng = new Random(11);
		double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE, sum = 0;
		for (int i = 0; i < 3000; i++) {
			double v = KickJitter.lookJitterDeg(p, rng);
			assertTrue(v >= -1.5 && v <= 1.5, "视线抖动越界: " + v);
			mn = Math.min(mn, v);
			mx = Math.max(mx, v);
			sum += v;
		}
		// 对称:均值应接近 0(3000 次抽样的容差)
		assertTrue(Math.abs(sum / 3000) < 0.1, "抖动不对称: 均值 " + sum / 3000);
		assertTrue(mx > 1.4 && mn < -1.4, "抖动未覆盖两端: " + mn + ".." + mx);
	}

	@Test
	void lookJitterDisabledWhenZero() {
		Random rng = new Random(1);
		// 显式发 0 = 关
		JsonObject off = new JsonObject();
		off.addProperty("kickLookJitterDeg", 0);
		assertEquals(0.0, KickJitter.lookJitterDeg(FlightParams.fromJson(off), rng), 0.0);
		// Lite：内置档是线上 r27 档，视线抖动默认 1.5°（对称、有界，见 lookJitterIsSymmetricAndBounded）。
		FlightParams d = FlightParams.defaults();
		assertEquals(1.5, d.kickLookJitterDeg, 0.0);
		double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
		for (int i = 0; i < 3000; i++) {
			double v = KickJitter.lookJitterDeg(d, rng);
			mn = Math.min(mn, v);
			mx = Math.max(mx, v);
		}
		assertTrue(mn <= -1.4 && mx >= 1.4, "内置视线抖动未覆盖两端: " + mn + ".." + mx);
	}

	@Test
	void absentKeysKeepTheBundledR27Cadence() {
		// 缺字段时回退内置档；Lite 的内置档就是线上 r27 档，缺字段不会把手感换回旧慢档。
		FlightParams p = FlightParams.fromJson(new JsonObject());
		Random rng = new Random(3);
		long ivl = KickJitter.intervalMs(p, rng);
		assertTrue(ivl >= 970 && ivl <= 1070, "踢间隔: " + ivl);
		long hold = KickJitter.holdMs(p, rng);
		assertTrue(hold >= 700 && hold <= 800, "持握: " + hold);
	}
}
