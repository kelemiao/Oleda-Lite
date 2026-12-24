package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.*;

import cn.oleda.find.town.TownTransitPlanner;
import java.util.List;
import org.junit.jupiter.api.Test;

class FlightModeSelectorTest {
    @Test
    void automaticModeUsesLocalFlightWhenGearIsReadyRegardlessOfManualPreference() {
        assertEquals(FlightModeSelector.Mode.LOCAL, FlightModeSelector.choose(true, false, true));
        assertEquals(FlightModeSelector.Mode.LOCAL, FlightModeSelector.choose(true, true, true));
    }

    @Test
    void automaticModeFallsBackToBotWhenGearIsNotReady() {
        assertEquals(FlightModeSelector.Mode.BOT, FlightModeSelector.choose(true, false, false));
        assertEquals(FlightModeSelector.Mode.BOT, FlightModeSelector.choose(true, true, false));
    }

    @Test
    void crossDimensionLocalTripCanUseBotRelayInBothNetherAndEnd() {
        for (String dimension : List.of("the_nether", "the_end")) {
            assertEquals(FlightModeSelector.Mode.LOCAL, FlightModeSelector.choose(true, true, true),
                    "bot assistance with teleportation must not switch the flight executor");
            var wrongDimension = new TownTransitPlanner.Candidate(
                    "home", "主世界的家", 0, 64, 0, "overworld", 1, 999);
            var relay = new TownTransitPlanner.Candidate(
                    TownTransitPlanner.RELAY_PREFIX + "route-test:" + dimension,
                    "中继点", 500, 64, 500, dimension, 500, 999);
            var plan = TownTransitPlanner.plan(List.of(wrongDimension, relay), List.of(),
                    1000, 500, 64.0, "minecraft:" + dimension, 20, true);
            assertEquals(relay, plan.teleport(), "cross-dimension pre-transit must select a target-dimension relay");
        }
    }

    @Test
    void disablingAutomaticModeHonorsTheManualChoice() {
        assertEquals(FlightModeSelector.Mode.LOCAL, FlightModeSelector.choose(false, true, false));
        assertEquals(FlightModeSelector.Mode.BOT, FlightModeSelector.choose(false, false, true));
    }
}
