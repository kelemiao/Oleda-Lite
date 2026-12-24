package cn.oleda.find;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FindKeyMappingsTest {
    @Test
    void everyBindingGoesThroughTheFabricRegistrar() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/cn/oleda/find/FindKeyMappings.java"));

        // Lite: realtime scan, local flight abort and the firework toggle.
        assertEquals(3, source.lines()
                .filter(line -> line.contains("Helper.registerKey"))
                .count());
    }

    @Test
    void liteBindsNoKeyForAScreenItDoesNotHave() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/cn/oleda/find/FindKeyMappings.java"));

        assertFalse(source.contains("key.oleda.phigros_menu"), "Lite has no waypoint menu to open");
        assertFalse(source.contains("key.oleda.settings"), "Lite has no settings screen to open; settings are /xfind 设置");
        assertEquals(3, source.lines()
                .filter(line -> line.contains("KEY_"))
                .count(), "one physical default per binding");
    }
}
