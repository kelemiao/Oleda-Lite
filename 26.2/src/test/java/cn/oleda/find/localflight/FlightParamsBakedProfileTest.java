package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Lite 的内置飞行档就是线上 r27 档（用户 2026-12-21：「离线飞直接使用r27参数就行」）。
 *
 * <p>没有服务器下发时飞的是内置档；校验通过后服务器会把同一份 params 再下发一次。
 * 这里拿线上文档的原样副本逐字段对照：离线和在线必须是同一套手感，改任何内置值都得有意识地改这份副本。
 * {@code flight-params/live-r27.json} 是 2026-12-21 从服务器 data/oleda-session/params.json 取的
 * （SHA-256 83371e07…），只去掉了服务器的调参备注。
 */
class FlightParamsBakedProfileTest {
	private static final String FIXTURE = "src/test/resources/flight-params/live-r27.json";

	@Test
	void builtInProfileIsFieldForFieldTheLiveR27Profile() throws Exception {
		JsonObject live = JsonParser.parseString(Files.readString(Path.of(FIXTURE))).getAsJsonObject()
				.getAsJsonObject("params");
		FlightParams parsed = FlightParams.fromJson(live);
		FlightParams shipped = FlightParams.defaults();

		List<String> missing = new ArrayList<>();
		List<String> different = new ArrayList<>();
		int fields = 0;
		for (Field field : FlightParams.class.getFields()) {
			if (Modifier.isStatic(field.getModifiers())) continue;
			fields++;
			if (!live.has(field.getName())) missing.add(field.getName());
			if (!Objects.equals(field.get(parsed), field.get(shipped))) {
				different.add(field.getName() + ": 线上=" + field.get(parsed) + " 内置=" + field.get(shipped));
			}
		}
		assertEquals(60, fields, "the profile has 60 fields");
		assertTrue(missing.isEmpty(), "fields the live document does not deliver: " + missing);
		assertTrue(different.isEmpty(),
				"built-in values that differ from the live r27 profile: " + String.join("; ", different));
	}

	@Test
	void anAbsentServerKeyFallsBackToTheSameR27Value() {
		FlightParams parsed = FlightParams.fromJson(new JsonObject());

		org.junit.jupiter.api.Assertions.assertAll(
				() -> assertEquals(970.0, parsed.kickJitterMinMs, 1e-9),
				() -> assertEquals(1070.0, parsed.kickJitterMaxMs, 1e-9),
				() -> assertEquals(800.0, parsed.cruiseKickIntervalMs, 1e-9),
				() -> assertEquals(0.0, parsed.cruiseAssistTarget, 1e-9),
				() -> assertEquals(0.0, parsed.cruiseAssistRate, 1e-9));
	}

	@Test
	void theServerCanStillOverrideTheBuiltInProfile() {
		JsonObject o = new JsonObject();
		o.addProperty("cruiseKickIntervalMs", 9000);
		FlightParams custom = FlightParams.fromJson(o);

		assertEquals(9000.0, custom.cruiseKickIntervalMs, 1e-9);
		assertEquals(FlightParams.defaults().kickCoastMs, custom.kickCoastMs, 1e-9, "untouched keys keep the r27 value");
	}
}
