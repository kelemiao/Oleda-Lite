package cn.oleda.find.localflight;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class FlightCoverageDefaultsTest {
    @Test void absentRemoteFieldsUseOnlyBundledDefaults() throws Exception {
        FlightParams shipped = FlightParams.defaults();
        FlightParams parsed = FlightParams.fromJson(new JsonObject());
        for (var field : FlightParams.class.getFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            assertEquals(field.get(shipped), field.get(parsed), field.getName());
        }
    }

    @Test void coverageDefaultsToZeroAndCannotEscapeValidRange() throws Exception {
        var field = FlightParams.class.getField("maxCruiseOverridePercent");
        // r27 是纯激流：巡航额外加速的预算为 0。
        assertEquals(0.0, field.getDouble(FlightParams.defaults()));
        for (double value : new double[]{-1, 0, 3, 100, 101}) {
            JsonObject json = new JsonObject(); json.addProperty(field.getName(), value);
            assertEquals(Math.max(0, Math.min(100, value)), field.getDouble(FlightParams.fromJson(json)));
        }
        JsonObject json = new JsonObject(); json.addProperty(field.getName(), Double.NaN);
        assertEquals(0.0, field.getDouble(FlightParams.fromJson(json)));
    }

    @Test void defaultProfileIsPureRiptideOnTheR27Cadence() {
        FlightParams p = FlightParams.defaults();
        // 纯激流：没有任何速度覆盖或接替保底。
        assertEquals(0, p.cruiseAssistTarget);
        assertEquals(0, p.cruiseAssistRate);
        assertEquals(0, p.cruiseAssistQuoteMin);
        assertEquals(0, p.cruiseCoastFloor);
        // Lite：内置档是线上 r27 档 —— 800ms 踢间隔 + 人形抖动，塌陷判定 40 m/s；
        // 不再是「长自然滑翔」的旧慢档（踢间隔 ≥ 8 秒）。
        assertEquals(800.0, p.cruiseKickIntervalMs, 1e-9);
        assertEquals(970.0, p.kickJitterMinMs, 1e-9);
        assertEquals(1070.0, p.kickJitterMaxMs, 1e-9);
        assertEquals(40.0, p.collapseMps, 1e-9);
        assertFalse(Arrays.stream(FlightParams.class.getFields()).anyMatch(f -> f.getName().equals("cruiseAssistFollowQuote")),
                "The fixed-target acceleration switch must be gone");
    }
}
