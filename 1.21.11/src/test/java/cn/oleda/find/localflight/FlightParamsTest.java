package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** 飞行调参插槽:DEFAULTS 值域、恶意/残缺下发值的净化、会话生命周期。 */
class FlightParamsTest {
	@Test
	void takeoffChargeIsIndependentOfLongCruiseJitterAndKeepsSafetyMargin() {
		JsonObject o = new JsonObject();
		o.addProperty("kickHoldJitterMinMs", 700);
		o.addProperty("kickHoldJitterMaxMs", 800);
		FlightParams p = FlightParams.fromJson(o);
		assertEquals(550, p.takeoffHoldMs);
		o.addProperty("takeoffHoldMs", 1);
		assertEquals(550, FlightParams.fromJson(o).takeoffHoldMs);
		o.addProperty("takeoffHoldMs", 600);
		assertEquals(600, FlightParams.fromJson(o).takeoffHoldMs);
		assertEquals(700, FlightParams.fromJson(o).kickHoldJitterMinMs);
		o.addProperty("ascentStopMarginBlocks", 170);
		assertEquals(170.0, FlightParams.fromJson(o).ascentStopMarginBlocks, 1e-9);
		assertEquals(200.0, FlightParams.fromJson(new JsonObject()).ascentStopMarginBlocks, 1e-9);
	}

	@AfterEach
	void tearDown() {
		FlightParams.clearServerParameters();
	}

	@Test
	void currentUsesDefaultsWithoutServerParameters() {
		FlightParams.clearServerParameters();
		assertSame(FlightParams.defaults(), FlightParams.current());
	}

	@Test
	void serverParametersApplyAndClear() {
		JsonObject o = new JsonObject();
		o.addProperty("cruiseCoastFloor", 12.5);
		FlightParams p = FlightParams.fromJson(o);
		assertNotNull(p);
		FlightParams.applyServerParameters(p);
		assertSame(p, FlightParams.current());
		assertEquals(12.5, FlightParams.current().cruiseCoastFloor);
		FlightParams.clearServerParameters();
		assertSame(FlightParams.defaults(), FlightParams.current());
	}

	@Test
	void missingFieldsUseBuiltInDefaults() {
		FlightParams p = FlightParams.fromJson(new JsonObject());
		assertNotNull(p);
		assertEquals(FlightParams.defaults().riptideHoldMs, p.riptideHoldMs, 1e-9);
	}

	@Test
	void hostileValuesAreClamped() {
		JsonObject o = new JsonObject();
		o.addProperty("riptideHoldMs", 1);          
		o.addProperty("verticalCap", 50);           
		o.addProperty("cruiseDirectSlope", -1);
		o.addProperty("fineMaxSpeed", Double.NaN);  
		o.addProperty("slowdownDist", 10);
		o.addProperty("nearDisableDist", 300);      
		o.addProperty("descendMidThreshold", 20);
		o.addProperty("descendFastThreshold", 10);  
		o.addProperty("cruiseYEnd", 2000);
		FlightParams p = FlightParams.fromJson(o);
		assertNotNull(p);
		assertTrue(p.riptideHoldMs >= 500);
		assertTrue(p.verticalCap <= 6.0);
		assertTrue(p.cruiseDirectSlope >= 0.02);
		assertEquals(FlightParams.defaults().fineMaxSpeed, p.fineMaxSpeed, 1e-9); 
		assertTrue(p.nearDisableDist < p.slowdownDist);
		assertTrue(p.descendMidThreshold < p.descendFastThreshold);
		assertTrue(p.cruiseYEnd <= 1000.0);
	}

	@Test
	void activeRetryKnobsParseAndClamp() {
		JsonObject o = new JsonObject();
		o.addProperty("reArmFirstPauseIntervals", 0);
		o.addProperty("collapseMps", 999);
		o.addProperty("collapseMs", 10);
		o.addProperty("relayMaxEpisodeMs", 10);
		o.addProperty("launchPitchDeg", -95);
		FlightParams p = FlightParams.fromJson(o);
		assertNotNull(p);
		assertEquals(1, p.reArmFirstPauseIntervals);
		assertEquals(150.0, p.collapseMps, 1e-9);
		assertEquals(200, (int) p.collapseMs);
		assertEquals(30000.0, p.relayMaxEpisodeMs, 1e-9);
		assertEquals(-89.0, p.launchPitchDeg, 1e-9);
		
		// Lite：内置档就是线上 r27 档（缺字段回退到它），整表对照见 FlightParamsBakedProfileTest。
		FlightParams d = FlightParams.fromJson(new JsonObject());
		assertEquals(1, d.reArmFirstPauseIntervals);
		assertEquals(40.0, d.collapseMps, 1e-9);
		assertEquals(400, (int) d.collapseMs);
		assertEquals(240000.0, d.relayMaxEpisodeMs, 1e-9);
	}

	@Test
	void kickJitterKnobsParseClampAndDefault() {
		
		// Lite：内置档就是线上 r27 档——人形抖动默认就在（踢间隔 970–1070、持握 700–800）。
		FlightParams d = FlightParams.fromJson(new JsonObject());
		assertEquals(970.0, d.kickJitterMinMs, 1e-9);
		assertEquals(1070.0, d.kickJitterMaxMs, 1e-9);
		assertEquals(700.0, d.kickHoldJitterMinMs, 1e-9);
		assertEquals(800.0, d.kickHoldJitterMaxMs, 1e-9);
		
		assertEquals(970.0, FlightParams.defaults().kickJitterMinMs, 1e-9);
		assertEquals(1070.0, FlightParams.defaults().kickJitterMaxMs, 1e-9);
		assertEquals(700.0, FlightParams.defaults().kickHoldJitterMinMs, 1e-9);
		assertEquals(800.0, FlightParams.defaults().kickHoldJitterMaxMs, 1e-9);
		
		assertEquals(0.0, FlightParams.fromJson(new JsonObject()).cruiseAssistTarget, 1e-9);
		assertEquals(0.0, FlightParams.defaults().cruiseAssistTarget, 1e-9);
		JsonObject assistOff = new JsonObject();
		assistOff.addProperty("cruiseAssistTarget", 0);
		assertEquals(0.0, FlightParams.fromJson(assistOff).cruiseAssistTarget, 1e-9);
		JsonObject assistHostile = new JsonObject();
		assistHostile.addProperty("cruiseAssistTarget", 999);
		assistHostile.addProperty("cruiseAssistRate", -1);
		FlightParams ap = FlightParams.fromJson(assistHostile);
		assertEquals(20.0, ap.cruiseAssistTarget, 1e-9);
		assertEquals(0.0, ap.cruiseAssistRate, 1e-9);   
		
		JsonObject off = new JsonObject();
		off.addProperty("kickJitterMinMs", 0);
		off.addProperty("kickJitterMaxMs", 0);
		off.addProperty("kickHoldJitterMinMs", 0);
		off.addProperty("kickHoldJitterMaxMs", 0);
		FlightParams o = FlightParams.fromJson(off);
		assertEquals(0.0, o.kickJitterMinMs, 1e-9);
		assertEquals(0.0, o.kickHoldJitterMaxMs, 1e-9);
		
		JsonObject hostile = new JsonObject();
		hostile.addProperty("kickJitterMinMs", 99999);
		hostile.addProperty("kickJitterMaxMs", -5);
		hostile.addProperty("kickHoldJitterMinMs", 99999);
		FlightParams p = FlightParams.fromJson(hostile);
		assertEquals(2000.0, p.kickJitterMinMs, 1e-9);
		assertEquals(0.0, p.kickJitterMaxMs, 1e-9);
		assertEquals(1500.0, p.kickHoldJitterMinMs, 1e-9);
	}

	@Test
	void inputShaperKnobsDefaultOnAndClamp() {
		// Lite：内置档就是线上 r27 档 —— 视觉假蓄力抑制 2000ms、视线抖动 1.5°、释放俯仰 -2°；
		// 纯激流：速度覆盖全 0，只有报价跟随的迟滞参数带着 r27 的值。
		FlightParams d = FlightParams.fromJson(new JsonObject());
		assertEquals(2000.0, d.kickVisualSuppressMs, 1e-9);
		assertEquals(1.5, d.kickLookJitterDeg, 1e-9);
		assertEquals(-2.0, d.kickReleasePitchDeg, 1e-9);
		assertEquals(0.0, d.cruiseAssistTarget, 1e-9);
		assertEquals(0.0, d.cruiseAssistRate, 1e-9);
		
		assertEquals(0.5, d.cruiseAssistQuoteUnder, 1e-9);
		assertEquals(0.0, d.cruiseAssistQuoteMin, 1e-9);
		assertEquals(1.0, d.cruiseAssistGap, 1e-9);
		
		assertEquals(2000.0, FlightParams.defaults().kickVisualSuppressMs, 1e-9);
		assertEquals(1.5, FlightParams.defaults().kickLookJitterDeg, 1e-9);
		assertEquals(1.0, FlightParams.defaults().cruiseAssistGap, 1e-9);
		
		JsonObject o = new JsonObject();
		o.addProperty("kickVisualSuppressMs", 999999);
		o.addProperty("kickLookJitterDeg", 90);
		o.addProperty("cruiseAssistQuoteUnder", 99);
		o.addProperty("cruiseAssistQuoteMin", 999);
		o.addProperty("cruiseAssistGap", -3);
		FlightParams p = FlightParams.fromJson(o);
		assertEquals(10000.0, p.kickVisualSuppressMs, 1e-9);
		assertEquals(8.0, p.kickLookJitterDeg, 1e-9);
		assertEquals(3.0, p.cruiseAssistQuoteUnder, 1e-9);
		assertEquals(20.0, p.cruiseAssistQuoteMin, 1e-9);
		assertEquals(0.0, p.cruiseAssistGap, 1e-9);
	}

	@Test
	void wireNamesMatchServerContract() {
		
		JsonObject o = JsonParser.parseString("""
{
  "cruiseYNether": 656,
  "cruiseYOverworld": 400,
  "cruiseYEnd": 397,
  "cruisePitchRad": -0.0873,
  "approachRadius": 30,
  "slowdownDist": 60,
  "nearDisableDist": 45,
  "arriveRadius": 3,
  "riptideHoldMs": 550,
  "riptideGapMs": 0,
  "cruiseKickIntervalMs": 800,
  "kickCoastMs": 250,
  "cruiseDirectSlope": 0.14,
  "fireworkIntervalMs": 15000,
  "fireworkIntervalFastMs": 5000,
  "fireworkFastDist": 150,
  "approachSpeed": 0.4,
  "approachSlopePerBlock": 0.0067,
  "fineGain": 0.3,
  "fineMaxSpeed": 2.5,
  "descendXzMax": 0.25,
  "descendXzGain": 0.18,
  "descendFastSpeed": 13,
  "descendMidSpeed": 3,
  "descendSlowSpeed": 0.5,
  "descendFastThreshold": 8,
  "descendMidThreshold": 2,
  "upRateRiptide": 0.35,
  "upRateFirework": 0.1,
  "ascendUpRate": 1,
  "ascendUpRateSlow": 0.3,
  "ascendSlowdownRemaining": 100,
  "verticalCap": 3,
  "alignTolerance": 0.05,
  "alignMaxSpeed": 0.08,
  "alignStableTicks": 4,
  "reArmFirstPauseIntervals": 1,
  "collapseMps": 40,
  "collapseMs": 600,
  "relayMaxEpisodeMs": 150000,
  "launchPitchDeg": -75,
  "kickJitterMinMs": 950,
  "kickJitterMaxMs": 1100,
  "kickHoldJitterMinMs": 600,
  "kickHoldJitterMaxMs": 700,
  "kickVisualSuppressMs": 2000,
  "kickLookJitterDeg": 1.5,
  "cruiseAssistTarget": 13.0,
  "cruiseAssistRate": 0.5,
  "cruiseAssistQuoteUnder": 0.5,
  "cruiseAssistQuoteMin": 7.0,
  "cruiseAssistGap": 0.5
}
""").getAsJsonObject();
		FlightParams p = FlightParams.fromJson(o);
		assertNotNull(p);
		assertEquals(656, (int) p.cruiseYNether);
		assertEquals(397, (int) p.cruiseYEnd);
		assertEquals(550, (int) p.riptideHoldMs);
		assertEquals(800, (int) p.cruiseKickIntervalMs);
		assertEquals(4, p.alignStableTicks);
		assertEquals(40.0, p.collapseMps, 1e-9);
		assertEquals(600, (int) p.collapseMs);
		assertEquals(150000.0, p.relayMaxEpisodeMs, 1e-9);
		assertEquals(-75.0, p.launchPitchDeg, 1e-9);
		assertEquals(950.0, p.kickJitterMinMs, 1e-9);
		assertEquals(1100.0, p.kickJitterMaxMs, 1e-9);
		assertEquals(600.0, p.kickHoldJitterMinMs, 1e-9);
		assertEquals(700.0, p.kickHoldJitterMaxMs, 1e-9);
		assertEquals(2000.0, p.kickVisualSuppressMs, 1e-9);
		assertEquals(1.5, p.kickLookJitterDeg, 1e-9);
		
		assertEquals(13.0, p.cruiseAssistTarget, 1e-9);
		assertEquals(0.5, p.cruiseAssistRate, 1e-9);
		assertEquals(0.5, p.cruiseAssistQuoteUnder, 1e-9);
		assertEquals(7.0, p.cruiseAssistQuoteMin, 1e-9);
		assertEquals(0.5, p.cruiseAssistGap, 1e-9);
		assertNotSame(FlightParams.defaults(), p);
	}

	@Test
	void fallbackLandsAtTheR27DescentSpeeds() {
		// Lite：内置档就是线上 r27 档。降落到点靠 18 / 5 / 0.5 三段水平速度；
		// r27 带近场直接减速（cruiseDirectSlope 0.2），不再是「无直接驱动」的旧慢档。
		FlightParams f = FlightParams.defaults();
		
		assertEquals(18.0, f.descendFastSpeed, 1e-9);
		assertEquals(0.5, f.descendSlowSpeed, 1e-9);
		assertEquals(0.2, f.cruiseDirectSlope, 1e-9);
	}
}
