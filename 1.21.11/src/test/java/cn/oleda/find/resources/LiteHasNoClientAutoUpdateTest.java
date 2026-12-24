package cn.oleda.find.resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Lite never replaces itself.
 *
 * <p>The update channels (server manifest, GitHub, Gitee) carry the full edition. Its packs are named
 * with plain numbers and {@code 1.13.138-lite} sorts below {@code 1.13.138}, so a Lite install that
 * ran the updater would be swapped for the full edition the next time the game closes. Lite keeps the
 * updater's code but reaches it from nowhere.
 */
class LiteHasNoClientAutoUpdateTest {
    @Test void noMainSourceReachesTheClientUpdater() throws Exception {
        List<String> users = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.toString().replace(java.io.File.separatorChar, '/');
                if (!name.endsWith(".java") || name.endsWith("/resources/ClientReleaseUpdate.java")) continue;
                if (Files.readString(file).contains("ClientReleaseUpdate")) users.add(name);
            }
        }
        assertTrue(users.isEmpty(), () -> "Lite must not reach the client updater; found in " + users);
        String updater = Files.readString(Path.of("src/main/java/cn/oleda/find/resources/ClientReleaseUpdate.java"));
        assertTrue(updater.contains("public static void tick()"), "the updater is kept, only left uncalled");
    }
}
