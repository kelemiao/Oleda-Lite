package cn.oleda.find.resources;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotificationOnceStoreTest {
    @TempDir
    Path temp;

    @Test
    void sameUpdateIsClaimedOnlyOnceAcrossReloadedStore() throws Exception {
        Path config = Files.createDirectories(temp.resolve("config"));
        String identity = "1.2.46:0123456789abcdef";

        assertTrue(NotificationOnceStore.claim(config, "client-update-ready", identity));
        assertFalse(NotificationOnceStore.claim(config, "client-update-ready", identity));
        assertTrue(NotificationOnceStore.claim(config, "client-update-ready",
                "1.2.47:fedcba9876543210"));
    }

    @Test
    void corruptStoreRecoversInsteadOfSuppressingFutureUpdates() throws Exception {
        Path config = Files.createDirectories(temp.resolve("config"));
        Path marker = config.resolve("oleda").resolve("notification-once.json");
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, "{broken");

        assertTrue(NotificationOnceStore.claim(config, "resource-updated", "resource-a"));
        assertFalse(NotificationOnceStore.claim(config, "resource-updated", "resource-a"));
    }
}
