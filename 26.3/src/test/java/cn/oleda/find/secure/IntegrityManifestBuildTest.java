package cn.oleda.find.secure;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

class IntegrityManifestBuildTest {
    @Test
    void finalJarBuildInjectsAnIntegrityManifest() throws Exception {
        String build = Files.readString(Path.of("build.gradle"));

        assertTrue(build.contains("assets/oleda/integrity.json"),
                "shadowJar must ship the manifest checked by IntegrityCheck");
        assertTrue(build.contains("cn/oleda/find/"),
                "the manifest generator must protect Oleda's own classes");
    }
}
