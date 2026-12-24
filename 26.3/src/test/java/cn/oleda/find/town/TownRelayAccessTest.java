package cn.oleda.find.town;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class TownRelayAccessTest {
    @ParameterizedTest
    @ValueSource(strings = {"拉特兰", ""})
    void ordinaryOrUnknownTownCanRelayToTheNearestBotPoint(String town) {
        TownPoints.setDetectedTown(town);
        TownPoints.applyCloud(List.of("椰汁橙", "潮汐亭", "拉特兰"), List.of(
                new TownPoints.CloudPoint("nk12:phome:far", "far", "nk12", "phome", "far",
                        900, 64, 0, "the_nether"),
                new TownPoints.CloudPoint("nk34:phome:near", "near", "nk34", "phome", "near",
                        100, 64, 0, "the_nether")), List.of());
        try {
            var candidates = TownTransitPlanner.candidatesFromState(0, 0, 105, 0, 64);
            var plan = TownTransitPlanner.plan(candidates, List.of(), 105, 0, 64,
                    "the_nether", 10, true);
            assertNotNull(plan.teleport(), "bot assistance must not depend on belonging to a bot town");
            assertEquals("relay:nk34:phome:near", plan.teleport().command());
            assertTrue(TownTransitPlanner.hasCandidateInDimension("the_nether"));
            assertFalse(candidates.stream().anyMatch(c -> c.command().equals("phome near")),
                    "another group's point must be used through its bot, not a player command");
        } finally {
            TownPoints.clearSession();
            TownPoints.setDetectedTown("");
        }
    }
}
