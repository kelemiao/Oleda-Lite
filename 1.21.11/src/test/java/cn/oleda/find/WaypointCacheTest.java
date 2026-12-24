package cn.oleda.find;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WaypointCacheTest {
    @TempDir Path dir;
    @Test void freshInstallOffersBundledSnapshotAndDecryptsBothPointsAndImages() throws Exception {
        assertEquals(7, Waypoints.availableVersion(dir));
        assertTrue(Waypoints.applyCached(dir, new byte[32], 7));
        assertEquals("fixture", Waypoints.points().getFirst().id());
        assertArrayEquals(new byte[]{1,2,3}, Waypoints.image("fixture"));
        Waypoints.clearSession();
        assertFalse(Waypoints.isLoaded());
    }
    @Test void newerDiskCacheIsPreferredAndMissingDiskCannotAdvertiseItsVersion() throws Exception {
        Waypoints.writeLocalVersion(dir, 9);
        assertEquals(7, Waypoints.availableVersion(dir));
        Files.copy(getClass().getResourceAsStream("/assets/oleda/waypoints.bin"), Waypoints.packageFile(dir));
        assertEquals(9, Waypoints.availableVersion(dir));
        assertTrue(Waypoints.applyCached(dir, new byte[32], 9));
        Waypoints.clearSession();
    }
    @Test void rejectedCacheForcesServerUpdateInsteadOfRetryingSameBundleForever() {
        Waypoints.writeLocalVersion(dir, 0);
        assertEquals(0, Waypoints.availableVersion(dir));
    }
    @Test void neverDecryptsBundleWithMismatchedVersionOrWrongKey() {
        assertFalse(Waypoints.applyCached(dir, new byte[32], 8));
        byte[] wrong = new byte[32]; wrong[0] = 1;
        assertFalse(Waypoints.applyCached(dir, wrong, 7));
        assertFalse(Waypoints.isLoaded());
    }
}
