package cn.oleda.find.localflight;

import cn.oleda.find.FindConfig;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class RetiredFlightOptionsTest {
    private static final Set<String> RETIRED = Set.of(
        "directDriveHorizontal", "cruiseDirectCap", "pureRiptide", "fastDetectUnsettled",
        "relayLiftBudget", "kickCadenceAltMs", "kickCadenceAbPeriodMs", "cruiseDipLift",
        "cruiseDipBelow", "cruiseDipMin", "kickAdaptiveMotionMs", "kickDoubleUseMs",
        "relaySkipAfterZeroMs", "cruiseAssistCoolMs", "cruiseAssistBelow");

    @Test void retiredControlsCannotBeReenabledThroughRemoteParameters() {
        Set<String> supported = Arrays.stream(FlightParams.class.getFields())
            .map(java.lang.reflect.Field::getName).collect(Collectors.toSet());
        assertTrue(java.util.Collections.disjoint(RETIRED, supported),
            () -> "Retired remote controls still exposed: " + supported.stream().filter(RETIRED::contains).toList());
        JsonObject old = new JsonObject();
        for (String key : RETIRED) old.addProperty(key, 9999);
        old.addProperty("cruiseAssistTarget", 13);
        old.addProperty("cruiseAssistRate", 2);
        old.addProperty("cruiseAssistGap", 1);
        FlightParams p = FlightParams.fromJson(old);
        assertEquals(13, p.cruiseAssistTarget);
        assertEquals(2, p.cruiseAssistRate);
        assertEquals(1, p.cruiseAssistGap);
    }

    @Test void walkAccelerationAndRetiredDipSwitchAreNoLongerConfigurable() {
        Set<String> fields = Arrays.stream(FindConfig.class.getFields())
            .map(java.lang.reflect.Field::getName).collect(Collectors.toSet());
        assertFalse(fields.contains("baritoneWalkSpeedBonus"), "Old configs must not enable walk acceleration");
        assertFalse(fields.contains("localDisableDipLift"));
    }
}
