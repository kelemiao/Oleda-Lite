package cn.oleda.find.resources;

import net.fabricmc.loader.api.Version;
import cn.oleda.find.secure.SecureSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.URI;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ClientReleaseUpdateTest {
    @TempDir Path temp;

    @EnabledIfEnvironmentVariable(named = "OLEDA_LIVE_UPDATE_TEST", matches = "true")
    @Test void liveUpdaterDiscoversAndDownloadsLatestFromPublicServer() throws Exception {
        var apply = SecureSession.class.getDeclaredMethod(
                "applyForTest", byte[].class, int.class, long.class,
                cn.oleda.find.localflight.FlightParams.class);
        apply.setAccessible(true);
        try {
            apply.invoke(null, new byte[32], 1, System.currentTimeMillis() + 120_000, null);
            int active = SecureSession.resourceConnection();
            var asset = ClientReleaseUpdate.discoverFor("oleda-versionpack", Version.parse("1.2.16"),
                    Version.parse("1.21.11"), active);
            assertNotNull(asset, "public updater must discover the released Versionpack");
            assertTrue(asset.version().compareTo(Version.parse("1.2.16")) > 0);
            assertTrue(asset.sources().size() >= 7);
            Path downloaded = Files.createTempFile(temp, "live-update-", ".pending");
            ClientReleaseUpdate.download(asset, downloaded, active);
            var environment = java.util.Map.of(
                    "minecraft", Version.parse("1.21.11"),
                    "java", Version.parse("21"),
                    "fabricloader", Version.parse("0.19.3"),
                    "fabric-api", Version.parse("0.141.6"));
            ClientReleaseUpdate.validate(downloaded, "oleda-versionpack", asset, environment);
        } finally {
            apply.invoke(null, null, 0, 0L, null);
        }
    }

    @Test void serverManifestKeepsOnlyTrustedDownloadSources() throws Exception {
        String manifest = """
                {
                  "schema": 1,
                  "id": "oleda-versionpack",
                  "version": "1.2.17",
                  "file": "Oleda-Versionpack-1.2.17.jar",
                  "bytes": 26332337,
                  "sha256": "39ce403a816434d14ba7b8a371d2e4b06f103a86636d5edfac5c11d20b636363",
                  "sources": [
                    {"name": "Oleda", "url": "https://edge.olela.online/client-releases/Oleda-Versionpack-1.2.17.jar"},
                    {"name": "GitHub", "url": "https://github.com/kelemiao/oleda/releases/download/versionpack-v1.2.17/Oleda-Versionpack-1.2.17.jar"},
                    {"name": "GH-Proxy", "url": "https://gh-proxy.org/https://github.com/kelemiao/oleda/releases/download/versionpack-v1.2.17/Oleda-Versionpack-1.2.17.jar"},
                    {"name": "Ghproxy.net", "url": "https://ghproxy.net/https://github.com/kelemiao/oleda/releases/download/versionpack-v1.2.17/Oleda-Versionpack-1.2.17.jar"},
                    {"name": "GH-CDN", "url": "https://cdn.gh-proxy.org/https://github.com/kelemiao/oleda/releases/download/versionpack-v1.2.17/Oleda-Versionpack-1.2.17.jar"},
                    {"name": "GithubProxy.cc", "url": "https://githubproxy.cc/https://github.com/kelemiao/oleda/releases/download/versionpack-v1.2.17/Oleda-Versionpack-1.2.17.jar"},
                    {"name": "Gitee", "url": "https://gitee.com/kelemiao/oleda-resources/releases/download/versionpack-v1.2.17/Oleda-Versionpack-1.2.17.jar"},
                    {"name": "evil", "url": "https://example.com/Oleda-Versionpack-1.2.17.jar"}
                  ]
                }
                """;
        var asset = ClientReleaseUpdate.selectManifest(manifest, Version.parse("1.2.16"),
                Version.parse("1.21.11"));
        assertEquals(Version.parse("1.2.17"), asset.version());
        assertEquals(7, asset.sources().size());
        assertTrue(asset.sources().stream().noneMatch(source -> source.name().equals("evil")));
    }

    @Test void giteeFeedLocatesSidecarManifestForNewerReleaseOnly() throws Exception {
        String feed = """
                [
                  {
                    "tag_name": "versionpack-v1.2.16",
                    "prerelease": false,
                    "assets": [
                      {"name": "Oleda-Versionpack-1.2.16.jar",
                       "browser_download_url": "https://gitee.com/kelemiao/oleda-resources/releases/download/versionpack-v1.2.16/Oleda-Versionpack-1.2.16.jar"}
                    ]
                  },
                  {
                    "tag_name": "versionpack-v1.2.17",
                    "prerelease": false,
                    "assets": [
                      {"name": "Oleda-Versionpack-1.2.17.jar",
                       "browser_download_url": "https://gitee.com/kelemiao/oleda-resources/releases/download/versionpack-v1.2.17/Oleda-Versionpack-1.2.17.jar"},
                      {"name": "Oleda-Versionpack-1.2.17.manifest.json",
                       "browser_download_url": "https://gitee.com/kelemiao/oleda-resources/releases/download/versionpack-v1.2.17/Oleda-Versionpack-1.2.17.manifest.json"}
                    ]
                  }
                ]
                """;
        assertEquals(List.of(URI.create(
                        "https://gitee.com/kelemiao/oleda-resources/releases/download/versionpack-v1.2.17/Oleda-Versionpack-1.2.17.manifest.json")),
                ClientReleaseUpdate.giteeManifestUris(feed, Version.parse("1.2.16")));
    }

    @Test void serverManifestRejectsBadDigestAndWrongFileName() throws Exception {
        String badDigest = """
                {"schema":1,"id":"oleda-versionpack","version":"1.2.17",
                 "file":"Oleda-Versionpack-1.2.17.jar","bytes":42,"sha256":"bad",
                 "sources":[{"name":"GitHub","url":"https://github.com/kelemiao/oleda/releases/download/v/Oleda-Versionpack-1.2.17.jar"}]}
                """;
        assertNull(ClientReleaseUpdate.selectManifest(badDigest, Version.parse("1.2.16"),
                Version.parse("1.21.11")));
        String wrongFile = badDigest.replace("sha256\":\"bad", "sha256\":\"39ce403a816434d14ba7b8a371d2e4b06f103a86636d5edfac5c11d20b636363")
                .replace("Oleda-Versionpack-1.2.17.jar\",\"bytes", "other.jar\",\"bytes");
        assertNull(ClientReleaseUpdate.selectManifest(wrongFile, Version.parse("1.2.16"),
                Version.parse("1.21.11")));
    }

    @Test void encryptedServerManifestUsesOnlyTheOledaEncryptedArtifact() throws Exception {
        String manifest = """
                {
                  "schema": 2,
                  "id": "oleda-versionpack",
                  "version": "1.2.68",
                  "format": "oledaenc-v1",
                  "file": "Oleda-Versionpack-1.2.68.oledaenc",
                  "bytes": 123456,
                  "sha256": "39ce403a816434d14ba7b8a371d2e4b06f103a86636d5edfac5c11d20b636363",
                  "sources": [
                    {"name": "Oleda", "url": "https://edge.olela.online/client-releases/Oleda-Versionpack-1.2.68.oledaenc"},
                    {"name": "GitHub", "url": "https://github.com/kelemiao/oleda/releases/download/versionpack-v1.2.68/Oleda-Versionpack-1.2.68.oledaenc"},
                    {"name": "Gitee", "url": "https://gitee.com/kelemiao/oleda-resources/releases/download/versionpack-v1.2.68/Oleda-Versionpack-1.2.68.oledaenc"}
                  ]
                }
                """;
        var asset = ClientReleaseUpdate.selectManifest(manifest, Version.parse("1.2.67"),
                Version.parse("1.21.11"));
        assertEquals(Version.parse("1.2.68"), asset.version());
        Method encrypted = null;
        try {
            encrypted = ClientReleaseUpdate.Asset.class.getDeclaredMethod("encrypted");
        } catch (NoSuchMethodException ignored) {
        }
        assertNotNull(encrypted, "encrypted manifest support is required");
        encrypted.setAccessible(true);
        assertTrue((boolean) encrypted.invoke(asset));
        assertEquals("Oleda-Versionpack-1.2.68.oledaenc", asset.name());
        assertEquals(3, asset.sources().size());
    }

    @Test void encryptedArtifactIsVerifiedThenDecryptedBeforeJarValidation() throws Exception {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) 6);
        byte[] plain = componentJar("1.21.11");
        byte[] encrypted = cn.oleda.find.resources.OledaReleaseCipher.seal(
                plain, key, "1.2.68");
        Path artifact = Files.write(temp.resolve("Oleda-Versionpack-1.2.68.oledaenc"), encrypted);
        var asset = new ClientReleaseUpdate.Asset(
                Version.parse("1.2.68"), artifact.getFileName().toString(),
                List.of(new ClientReleaseUpdate.Source("Oleda",
                        URI.create("https://edge.olela.online/client-releases/" + artifact.getFileName()))),
                encrypted.length, ReleaseInstaller.sha256(artifact), true);

        Method decrypt = null;
        try {
            decrypt = ClientReleaseUpdate.class.getDeclaredMethod(
                    "decryptRelease", Path.class, ClientReleaseUpdate.Asset.class, byte[].class);
        } catch (NoSuchMethodException ignored) {
        }
        assertNotNull(decrypt, "the updater must decrypt encrypted releases before validation");
        decrypt.setAccessible(true);
        Method decryptMethod = decrypt;
        byte[] opened = (byte[]) decryptMethod.invoke(null, artifact, asset, key);
        assertArrayEquals(plain, opened);
        encrypted[encrypted.length - 1] ^= 1;
        Files.write(artifact, encrypted);
        assertThrows(java.lang.reflect.InvocationTargetException.class,
                () -> decryptMethod.invoke(null, artifact, asset, key));
    }

    @Test void decryptedArtifactValidatesAgainstItsPlaintextContents() throws Exception {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) 9);
        byte[] plain = versionpackJar("1.2.68", "1.21.11");
        byte[] encrypted = cn.oleda.find.resources.OledaReleaseCipher.seal(
                plain, key, "1.2.68");
        Path ciphertext = Files.write(temp.resolve("encrypted.oledaenc"), encrypted);
        var asset = new ClientReleaseUpdate.Asset(
                Version.parse("1.2.68"), "Oleda-Versionpack-1.2.68.oledaenc",
                List.of(new ClientReleaseUpdate.Source("Oleda",
                        URI.create("https://edge.olela.online/client-releases/Oleda-Versionpack-1.2.68.oledaenc"))),
                encrypted.length, ReleaseInstaller.sha256(ciphertext), true);
        Path plaintext = Files.write(temp.resolve("decrypted.pending.jar"), plain);
        var environment = java.util.Map.of(
                "minecraft", Version.parse("1.21.11"),
                "java", Version.parse("21"),
                "fabricloader", Version.parse("0.19.3"),
                "fabric-api", Version.parse("0.141.6"));

        assertDoesNotThrow(() ->
                ClientReleaseUpdate.validate(plaintext, "oleda-versionpack", asset, environment));
    }

    @Test void verifiesVersionpackComponentAfterOtherZipEntries() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var inner = new ZipOutputStream(bytes)) {
            for (int i = 0; i < 64; i++) {
                inner.putNextEntry(new ZipEntry("other/" + i));
                inner.closeEntry();
            }
            entry(inner, "fabric.mod.json", """
                    {"id":"oleda","version":"1.13.47",
                     "depends":{"minecraft":"~1.21.11","java":">=21","fabricloader":">=0.19.3","fabric-api":">=0.141.6"}}
                    """);
        }
        Path file = temp.resolve("new.jar");
        try (var outer = new ZipOutputStream(Files.newOutputStream(file))) {
            entry(outer, "fabric.mod.json", """
                    {"id":"oleda-versionpack","version":"1.2.7",
                     "depends":{"minecraft":["~1.21.11","~26.2"],"java":">=21","fabricloader":">=0.19.3"},
                     "jars":[{"file":"META-INF/jars/oleda.jar"}]}
                    """);
            outer.putNextEntry(new ZipEntry("META-INF/jars/oleda.jar"));
            outer.write(bytes.toByteArray());
            outer.closeEntry();
        }
        var asset = new ClientReleaseUpdate.Asset(Version.parse("1.2.7"), "Oleda-Versionpack-1.2.7.jar",
                URI.create("https://github.com/kelemiao/oleda/releases/download/test/Oleda-Versionpack-1.2.7.jar"),
                Files.size(file), ReleaseInstaller.sha256(file));
        var environment = java.util.Map.of("minecraft", Version.parse("1.21.11"), "java", Version.parse("21"),
                "fabricloader", Version.parse("0.19.3"), "fabric-api", Version.parse("0.141.6"));
        ClientReleaseUpdate.validate(file, "oleda-versionpack", asset, environment);
        var oldApi = new java.util.HashMap<>(environment);
        oldApi.put("fabric-api", Version.parse("0.141.5"));
        assertThrows(java.io.IOException.class, () -> ClientReleaseUpdate.validate(file, "oleda-versionpack", asset, oldApi));
        var wrongGame = new java.util.HashMap<>(environment);
        wrongGame.put("minecraft", Version.parse("26.2"));
        assertThrows(java.io.IOException.class, () -> ClientReleaseUpdate.validate(file, "oleda-versionpack", asset, wrongGame));
    }

    @Test void acceptsThreeVersionVersionpackAndSelectsTheRunningComponent() throws Exception {
        Path file = temp.resolve("three-versions.jar");
        try (var outer = new ZipOutputStream(Files.newOutputStream(file))) {
            entry(outer, "fabric.mod.json", """
                    {"id":"oleda-versionpack","version":"1.2.48",
                     "depends":{"minecraft":["~1.21.11","~26.2","~26.3"],"java":">=21","fabricloader":">=0.19.3"},
                     "jars":[
                       {"file":"META-INF/jars/Oleda-1.21.11-1.13.83.jar"},
                       {"file":"META-INF/jars/Oleda-26.2-1.13.83.jar"},
                       {"file":"META-INF/jars/Oleda-26.3-1.13.83.jar"}]}
                    """);
            for (String minecraft : new String[]{"1.21.11", "26.2", "26.3"}) {
                outer.putNextEntry(new ZipEntry("META-INF/jars/Oleda-" + minecraft + "-1.13.83.jar"));
                outer.write(componentJar(minecraft));
                outer.closeEntry();
            }
        }
        var asset = new ClientReleaseUpdate.Asset(Version.parse("1.2.48"), "Oleda-Versionpack-1.2.48.jar",
                URI.create("https://github.com/kelemiao/oleda/releases/download/test/Oleda-Versionpack-1.2.48.jar"),
                Files.size(file), ReleaseInstaller.sha256(file));
        var environment = java.util.Map.of("minecraft", Version.parse("1.21.11"), "java", Version.parse("21"),
                "fabricloader", Version.parse("0.19.3"), "fabric-api", Version.parse("0.141.6"));
        ClientReleaseUpdate.validate(file, "oleda-versionpack", asset, environment);
    }

    @Test void installerBacksUpVerifiedOldJarAndRefusesToReplaceUserChanges() throws Exception {
        Path installed = Files.writeString(temp.resolve("old.jar"), "old");
        Path staged = Files.writeString(temp.resolve("staged.pending"), "new");
        String old = ReleaseInstaller.sha256(installed);
        String update = ReleaseInstaller.sha256(staged);
        long exitedPid = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-version").redirectErrorStream(true).start().onExit().get().pid();
        String[] args = {Long.toString(exitedPid), installed.toString(), staged.toString(), old, update};
        Files.writeString(staged, "corrupt");
        assertThrows(java.io.IOException.class, () -> ReleaseInstaller.main(args));
        assertEquals("old", Files.readString(installed));
        Files.writeString(staged, "new");
        Files.writeString(installed, "changed");
        assertThrows(java.io.IOException.class, () -> ReleaseInstaller.main(args));
        assertEquals("changed", Files.readString(installed));
        Files.writeString(installed, "old");
        ReleaseInstaller.main(args);
        assertEquals("new", Files.readString(installed));
        assertEquals("old", Files.readString(temp.resolve("backups").resolve(old + ".jar")));
        assertFalse(Files.exists(staged));
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static byte[] componentJar(String minecraft) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            entry(zip, "fabric.mod.json", """
                    {"id":"oleda","version":"1.13.83",
                     "depends":{"minecraft":"~%s","java":">=21","fabricloader":">=0.19.3","fabric-api":">=0.141.6"}}
                    """.formatted(minecraft));
        }
        return bytes.toByteArray();
    }

    private static byte[] versionpackJar(String version, String minecraft) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var outer = new ZipOutputStream(bytes)) {
            entry(outer, "fabric.mod.json", """
                    {"id":"oleda-versionpack","version":"%s",
                     "depends":{"minecraft":["~1.21.11","~26.2","~26.3"],
                     "java":">=21","fabricloader":">=0.19.3"},
                     "jars":[{"file":"META-INF/jars/oleda.jar"}]}
                    """.formatted(version));
            outer.putNextEntry(new ZipEntry("META-INF/jars/oleda.jar"));
            outer.write(componentJar(minecraft));
            outer.closeEntry();
        }
        return bytes.toByteArray();
    }
}

