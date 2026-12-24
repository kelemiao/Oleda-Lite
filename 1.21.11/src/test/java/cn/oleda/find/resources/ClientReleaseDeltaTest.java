package cn.oleda.find.resources;

import cn.oleda.find.secure.SecureSession;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.fabricmc.loader.api.Version;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ClientReleaseDeltaTest {
    @TempDir Path temp;
    private static final String VERSION = "1.2.70";

    @AfterEach void clearSession() { SecureSession.clear("client release delta cleanup"); }

    @Test void signedDeltaRebuildsTheExactOuterJarWithoutDownloadingFullCiphertext() throws Exception {
        Fixture f = fixture(false, UnaryOperator.identity());
        authorize(f.delta(), f.asset().digest());
        var requested = new ArrayList<String>();
        Path result = prepare(f, (asset, path) -> {
            requested.add(asset.name());
            assertEquals(f.delta().patchSha256(), asset.digest());
            Files.write(path, f.patch());
        });
        assertArrayEquals(f.target(), Files.readAllBytes(result));
        assertEquals(List.of(f.delta().fileName()), requested);
        assertOnlyResultAndInstalledRemain(result);
    }

    @Test void patchFailureFallsBackToFullExactlyOnceWithAFreshReleaseKeyCopy() throws Exception {
        Fixture f = fixture(false, UnaryOperator.identity());
        authorize(f.delta(), f.asset().digest());
        var requested = new ArrayList<String>();
        Path result = prepare(f, (asset, path) -> {
            requested.add(asset.name());
            if (asset.name().endsWith(".oledadeltaenc")) {
                byte[] corrupt = f.patch().clone(); corrupt[corrupt.length - 1] ^= 1;
                Files.write(path, corrupt);
            } else Files.write(path, f.full());
        });
        assertArrayEquals(f.target(), Files.readAllBytes(result));
        assertEquals(List.of(f.delta().fileName(), f.asset().name()), requested);
        assertOnlyResultAndInstalledRemain(result);
    }

    @Test void invalidReconstructedJarFallsBackToFullInsteadOfBeingStaged() throws Exception {
        Fixture f = fixture(true, UnaryOperator.identity());
        authorize(f.delta(), f.asset().digest());
        var requested = new ArrayList<String>();
        Path result = prepare(f, (asset, path) -> {
            requested.add(asset.name());
            Files.write(path, asset.name().endsWith(".oledadeltaenc") ? f.patch() : f.full());
        });
        assertArrayEquals(f.target(), Files.readAllBytes(result));
        assertEquals(List.of(f.delta().fileName(), f.asset().name()), requested);
    }

    @Test void authenticatedButWrongAadFallsBackOnceAndDoesNotReuseTheConsumedKey() throws Exception {
        Fixture f = fixture(false, aad -> aad.replace("release=" + VERSION, "release=1.2.71"));
        authorize(f.delta(), f.asset().digest());
        var requested = new ArrayList<String>();
        Path result = prepare(f, (asset, path) -> {
            requested.add(asset.name());
            Files.write(path, asset.name().endsWith(".oledadeltaenc") ? f.patch() : f.full());
        });
        assertArrayEquals(f.target(), Files.readAllBytes(result));
        assertEquals(List.of(f.delta().fileName(), f.asset().name()), requested);
    }

    @Test void socketTimeoutIsATransferFailureAndFallsBackToFullOnce() throws Exception {
        Fixture f = fixture(false, UnaryOperator.identity());
        authorize(f.delta(), f.asset().digest());
        var requested = new ArrayList<String>();
        Path result = prepare(f, (asset, path) -> {
            requested.add(asset.name());
            if (asset.name().endsWith(".oledadeltaenc")) throw new java.net.SocketTimeoutException("patch source timeout");
            Files.write(path, f.full());
        });
        assertArrayEquals(f.target(), Files.readAllBytes(result));
        assertEquals(List.of(f.delta().fileName(), f.asset().name()), requested);
    }

    @Test void failedFullFallbackIsNotRetried() throws Exception {
        Fixture f = fixture(false, UnaryOperator.identity());
        authorize(f.delta(), f.asset().digest());
        var requested = new ArrayList<String>();
        var failure = assertThrows(InvocationTargetException.class, () -> prepare(f, (asset, path) -> {
            requested.add(asset.name()); throw new IOException("source unavailable");
        }));
        assertInstanceOf(IOException.class, failure.getCause());
        assertEquals(List.of(f.delta().fileName(), f.asset().name()), requested);
        assertOnlyInstalledRemains();
    }

    @Test void wrongInstalledOuterShaSkipsPatchBeforeAnyPatchRequest() throws Exception {
        Fixture f = fixture(false, UnaryOperator.identity());
        authorize(f.delta(), f.asset().digest());
        Files.writeString(f.base(), "changed installed outer JAR");
        var requested = new ArrayList<String>();
        Path result = prepare(f, (asset, path) -> {
            requested.add(asset.name()); Files.write(path, f.full());
        });
        assertEquals(List.of(f.asset().name()), requested);
        assertArrayEquals(f.target(), Files.readAllBytes(result));
    }

    @Test void noSignedDeltaIgnoresPublicManifestDeltaAndUsesOnlyFull() throws Exception {
        Fixture f = fixture(false, UnaryOperator.identity());
        authorize(null, f.asset().digest());
        var requested = new ArrayList<String>();
        Path result = prepare(f, (asset, path) -> {
            requested.add(asset.name()); Files.write(path, f.full());
        });
        assertEquals(List.of(f.asset().name()), requested);
        assertArrayEquals(f.target(), Files.readAllBytes(result));
    }

    @Test void cancellationAndConnectionChangeNeverFallBackToFull() throws Exception {
        for (boolean changeConnection : new boolean[]{false, true}) {
            Fixture f = fixture(false, UnaryOperator.identity());
            authorize(f.delta(), f.asset().digest());
            var requested = new ArrayList<String>();
            var failure = assertThrows(InvocationTargetException.class, () -> prepare(f, (asset, path) -> {
                requested.add(asset.name());
                if (changeConnection) {
                    SecureSession.clear("new connection");
                    authorize(f.delta(), f.asset().digest());
                    throw new IOException("connection changed during patch");
                }
                throw new InterruptedIOException("cancelled patch");
            }));
            assertInstanceOf(InterruptedIOException.class, failure.getCause());
            assertEquals(List.of(f.delta().fileName()), requested);
            assertOnlyInstalledRemains();
            Files.delete(f.base());
        }
    }

    @Test void schemaTwoMalformedOptionalDeltaDoesNotHideAValidFullArtifact() throws Exception {
        Fixture f = fixture(false, UnaryOperator.identity());
        var root = new JsonObject(); root.addProperty("schema", 2); root.addProperty("id", "oleda-versionpack");
        root.addProperty("version", VERSION); root.addProperty("format", "oledaenc-v1");
        root.addProperty("file", f.asset().name()); root.addProperty("bytes", f.full().length);
        root.addProperty("sha256", f.asset().digest());
        var source = new JsonObject(); source.addProperty("name", "Oleda"); source.addProperty("url", f.asset().uri().toString());
        var sources = new JsonArray(); sources.add(source); root.add("sources", sources);
        root.addProperty("delta", "malformed and never trusted");
        var selected = ClientReleaseUpdate.selectManifest(root.toString(), Version.parse("1.2.69"), Version.parse("26.3"));
        assertNotNull(selected);
        assertEquals(f.asset().digest(), selected.digest());
    }

    private Path prepare(Fixture fixture, Transfer transfer) throws Exception {
        Class<?> downloader = null;
        try { downloader = Class.forName("cn.oleda.find.resources.ClientReleaseUpdate$Downloader"); }
        catch (ClassNotFoundException ignored) {}
        assertNotNull(downloader, "delta-first release preparation is required");
        Object network = Proxy.newProxyInstance(downloader.getClassLoader(), new Class<?>[]{downloader},
                (proxy, method, args) -> {
                    transfer.download((ClientReleaseUpdate.Asset) args[0], (Path) args[1]); return null;
                });
        Method prepare = ClientReleaseUpdate.class.getDeclaredMethod("prepareRelease", Path.class, String.class,
                Map.class, ClientReleaseUpdate.Asset.class, Path.class, int.class, downloader);
        prepare.setAccessible(true);
        return (Path) prepare.invoke(null, fixture.base(), "oleda-versionpack", environment(), fixture.asset(),
                temp, SecureSession.resourceConnection(), network);
    }

    private Fixture fixture(boolean invalidTarget, UnaryOperator<String> change) throws Exception {
        byte[] target = versionpackJar();
        byte[] reconstructed = invalidTarget ? "not a valid Fabric versionpack JAR".repeat(128).getBytes(StandardCharsets.UTF_8) : target;
        byte[] original = Arrays.copyOf(reconstructed, reconstructed.length + 1);
        original[original.length - 1] = 7;
        String baseSha = OledaReleaseDeltaCipherTest.sha(original);
        Path base = temp.resolve("installed.jar"); Files.write(base, original);
        byte[] full = OledaReleaseCipher.seal(target, OledaReleaseDeltaCipherTest.key(), VERSION);
        String fullSha = OledaReleaseDeltaCipherTest.sha(full);
        String targetSha = OledaReleaseDeltaCipherTest.sha(reconstructed);
        var bytes = new ByteArrayOutputStream();
        try (var raw = new DataOutputStream(bytes)) {
            raw.write(new byte[]{'O', 'D', 'L', 'T', 'A', '1', 0, 0});
            raw.writeLong(original.length); raw.writeLong(reconstructed.length);
            raw.write(HexFormat.of().parseHex(baseSha)); raw.write(HexFormat.of().parseHex(targetSha));
            raw.writeInt(1); raw.writeByte(0); raw.writeLong(0); raw.writeInt(reconstructed.length);
        }
        byte[] patch = OledaReleaseDeltaCipherTest.seal(bytes.toByteArray(), OledaReleaseDeltaCipherTest.key(),
                baseSha, original.length, targetSha, reconstructed.length, fullSha, VERSION, change);
        var delta = new ReleaseDelta("oleda-copy-add-v1", baseSha, original.length, targetSha,
                reconstructed.length, OledaReleaseDeltaCipherTest.sha(patch), patch.length,
                List.of(new ReleaseDelta.Source("Oleda", URI.create(ReleaseDeltaTest.url(VERSION)))), fullSha, VERSION);
        var asset = new ClientReleaseUpdate.Asset(Version.parse(VERSION), "Oleda-Versionpack-" + VERSION + ".oledaenc",
                List.of(new ClientReleaseUpdate.Source("Oleda", URI.create(
                        "https://edge.olela.online/client-releases/Oleda-Versionpack-" + VERSION + ".oledaenc"))),
                full.length, fullSha, true);
        assertTrue(patch.length < full.length, "fixture must represent a useful delta");
        return new Fixture(base, target, full, patch, delta, asset);
    }

    private void authorize(ReleaseDelta delta, String fullSha) throws Exception {
        var payload = new JsonObject(); payload.addProperty("leaseUntil", System.currentTimeMillis() + 600_000);
        var data = new JsonObject(); data.addProperty("k", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        data.addProperty("ver", 1); payload.add("dataKey", data);
        var release = new JsonObject(); release.addProperty("version", VERSION);
        release.addProperty("sha256", fullSha);
        release.addProperty("k", Base64.getUrlEncoder().withoutPadding().encodeToString(OledaReleaseDeltaCipherTest.key()));
        if (delta != null) release.add("delta", json(delta));
        payload.add("releaseKey", release);
        Method apply = SecureSession.class.getDeclaredMethod("applyPayload", JsonObject.class, String.class);
        apply.setAccessible(true); apply.invoke(null, payload, "ReleaseDeltaTest");
    }

    private static JsonObject json(ReleaseDelta delta) {
        var json = new JsonObject(); json.addProperty("codec", delta.codec());
        json.addProperty("baseSha256", delta.baseSha256()); json.addProperty("baseBytes", delta.baseBytes());
        json.addProperty("targetSha256", delta.targetSha256()); json.addProperty("targetBytes", delta.targetBytes());
        json.addProperty("patchSha256", delta.patchSha256()); json.addProperty("patchBytes", delta.patchBytes());
        json.addProperty("fullCipherSha256", delta.fullCipherSha256()); json.addProperty("targetVersion", delta.targetVersion());
        var sources = new JsonArray();
        for (var entry : delta.sources()) {
            var source = new JsonObject(); source.addProperty("name", entry.name()); source.addProperty("url", entry.url().toString());
            sources.add(source);
        }
        json.add("sources", sources); return json;
    }

    private void assertOnlyResultAndInstalledRemain(Path result) throws IOException {
        try (var files = Files.list(temp)) {
            assertEquals(List.of("installed.jar", result.getFileName().toString()).stream().sorted().toList(),
                    files.map(path -> path.getFileName().toString()).sorted().toList());
        }
    }

    private void assertOnlyInstalledRemains() throws IOException {
        try (var files = Files.list(temp)) {
            assertEquals(List.of("installed.jar"), files.map(path -> path.getFileName().toString()).toList());
        }
    }

    private static byte[] versionpackJar() throws Exception {
        var innerBytes = new ByteArrayOutputStream();
        try (var inner = new ZipOutputStream(innerBytes)) {
            entry(inner, "fabric.mod.json", """
                    {"id":"oleda","version":"1.13.83","depends":{"minecraft":"~26.3",
                    "java":">=21","fabricloader":">=0.19.3","fabric-api":">=0.141.6"}}
                    """.getBytes(StandardCharsets.UTF_8));
            byte[] filler = new byte[8192]; new java.util.Random(31).nextBytes(filler);
            entry(inner, "cn/oleda/find/OledaFind.class", filler);
        }
        var outerBytes = new ByteArrayOutputStream();
        try (var outer = new ZipOutputStream(outerBytes)) {
            entry(outer, "fabric.mod.json", ("""
                    {"id":"oleda-versionpack","version":"%s","depends":{"minecraft":"~26.3",
                    "java":">=21","fabricloader":">=0.19.3"},"jars":[{"file":"META-INF/jars/oleda.jar"}]}
                    """).formatted(VERSION).getBytes(StandardCharsets.UTF_8));
            entry(outer, "META-INF/jars/oleda.jar", innerBytes.toByteArray());
        }
        return outerBytes.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String path, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(path)); zip.write(bytes); zip.closeEntry();
    }

    private static Map<String, Version> environment() throws Exception {
        return Map.of("minecraft", Version.parse("26.3"), "java", Version.parse("21"),
                "fabricloader", Version.parse("0.19.3"), "fabric-api", Version.parse("0.141.6"));
    }

    @FunctionalInterface private interface Transfer {
        void download(ClientReleaseUpdate.Asset asset, Path file) throws Exception;
    }
    private record Fixture(Path base, byte[] target, byte[] full, byte[] patch, ReleaseDelta delta,
                           ClientReleaseUpdate.Asset asset) {}
}
