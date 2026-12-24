package cn.oleda.find.compat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class XaeroCompatibilityTest {
    @Test void realFabricWaypointApiFloorIs262Not2642() {
        assertFalse(XaeroCompatibility.supportsWaypoints("26.1.4"));
        assertTrue(XaeroCompatibility.supportsWaypoints("26.2.0"));
        assertTrue(XaeroCompatibility.supportsWaypoints("26.6.2"));
        assertFalse(XaeroCompatibility.supportsWaypoints("unknown"));
        assertFalse(XaeroCompatibility.supportsWaypoints(""));
    }
    @Test void worldMapFloorsFollowTheMinecraftSpecificReleases() {
        assertTrue(XaeroCompatibility.supportsWorldMap("1.21.11", "1.40.0"));
        assertFalse(XaeroCompatibility.supportsWorldMap("26.2", "1.40.0"));
        assertTrue(XaeroCompatibility.supportsWorldMap("26.2", "1.41.0"));
        assertTrue(XaeroCompatibility.supportsWorldMap("26.2", "1.47.2"));
        assertFalse(XaeroCompatibility.supportsWorldMap("26.2", ""));
    }
}
