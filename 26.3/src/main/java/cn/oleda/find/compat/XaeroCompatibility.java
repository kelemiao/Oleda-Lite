package cn.oleda.find.compat;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.SemanticVersion;
import net.fabricmc.loader.api.VersionParsingException;

/** Optional integrations. Floors were checked against the real Fabric release bytecode. */
public final class XaeroCompatibility {
    public static final String MIN_MINIMAP = "26.2.0";
    private static boolean waypointApiFailed;

    private XaeroCompatibility() {}

    public static boolean supportsWaypoints(String version) { return atLeast(version, MIN_MINIMAP); }

    public static boolean supportsWorldMap(String minecraft, String version) {
        return atLeast(version, minecraft.startsWith("1.21.11") ? "1.40.0" : "1.41.0");
    }

    private static boolean atLeast(String version, String minimum) {
        if (version == null || version.isBlank()) return false;
        try { return SemanticVersion.parse(version).compareTo(SemanticVersion.parse(minimum)) >= 0; }
        catch (VersionParsingException error) { return false; }
    }

    public static String installedVersion(String id) {
        return FabricLoader.getInstance().getModContainer(id)
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("");
    }

    public static boolean waypointsAvailable() {
        return !waypointApiFailed && supportsWaypoints(installedVersion("xaerominimap"));
    }

    public static void disableWaypoints(LinkageError error) {
        if (!waypointApiFailed) System.err.println("[Oleda] Xaero waypoint API unavailable; independent tracking remains active: " + error);
        waypointApiFailed = true;
    }
}
