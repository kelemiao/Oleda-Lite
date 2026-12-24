package cn.oleda.find.town;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TownPointsEnclosurePolicyTest {
    private static TownPoints.CloudPoint point(String key, String method, String arg) {
        return new TownPoints.CloudPoint(key, key, "nk34", method, arg, 1, 2, 3, "overworld");
    }

    @Test void registeredPublicPointsAreReportableButNotLocallyBlacklisted() {
        TownPoints.applyCloud(List.of("潮汐亭"),
                List.of(point("nk34:phome:22", "phome", "(禁止删除)刷沙机收集")),
                List.of());

        String command = "phome (禁止删除)刷沙机收集";
        assertEquals("nk34:phome:22", TownPoints.registeredCloudPointKey("phome", command));
        assertFalse(TownPoints.isClosedTownPoint(command));
    }

    @Test void unregisteredThirdPartyPhomeRemainsAutoBlacklistable() {
        TownPoints.applyCloud(List.of(), List.of(), List.of());

        String command = "phome unregistered-home";
        assertEquals("", TownPoints.registeredCloudPointKey("phome", command));
        assertTrue(TownPoints.markClosedTownPoint(command));
        assertTrue(TownPoints.isClosedTownPoint(command));
    }

    @Test void closedTownPointsComeBackAfterReload() throws Exception {
        String command = "phome reload-check-unique";
        assertTrue(TownPoints.markClosedTownPoint(command));
        var toJson = TownPoints.class.getDeclaredMethod("toJson");
        toJson.setAccessible(true);
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("oleda-town-points");
        java.nio.file.Files.writeString(dir.resolve("town-points.json"), toJson.invoke(null).toString());
        TownPoints.load(dir);
        assertTrue(TownPoints.isClosedTownPoint(command));
    }

    @Test void enclosureOutboxKeepsServerPointKeyAndRetryCount() {
        TownPoints.applyCloud(List.of(), List.of(), List.of());
        TownPoints.enqueueEnclosureReport("phome", "nk34:phome:22",
                "phome (禁止删除)刷沙机收集", 1, 2, 3, "overworld");
        TownPoints.enqueueEnclosureReport("phome", "nk34:phome:22",
                "phome (禁止删除)刷沙机收集", 1, 2, 3, "overworld");

        var item = TownPoints.peekEnclosureReport();
        assertNotNull(item);
        assertEquals("nk34:phome:22", item.pointKey());
        assertEquals(0, item.attempts());
        TownPoints.failEnclosureReport(item);
        TownPoints.enqueueEnclosureReport("phome", "nk34:phome:22",
                "phome (禁止删除)刷沙机收集", 1, 2, 3, "overworld");
        assertEquals(1, TownPoints.peekEnclosureReport().attempts());
    }

    @Test void relayCandidatesCarryTheExactServerPointKey() {
        TownPoints.applyCloud(List.of(),
                List.of(point("nk34:phome:9", "phome", "(禁止删除)主城")),
                List.of());

        var candidates = TownTransitPlanner.candidatesFromState(0, 0, 500, 500, Double.NaN);
        var relay = candidates.stream()
                .filter(c -> c.command().startsWith(TownTransitPlanner.RELAY_PREFIX))
                .findFirst().orElseThrow();
        assertEquals("nk34:phome:9", relay.pointKey());
    }
}
