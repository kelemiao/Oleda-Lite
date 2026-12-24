package cn.oleda.find;

import cn.oleda.find.resources.ResourceDownloadCache;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CloudUiAssetsTest {
    @TempDir Path temp;

    @AfterEach void cleanup() {
        CloudUiAssets.resetForTests();
    }

    @Test void installsVerifiedCloudAssetsAndExposesThemByResourcePath() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] zip = archive(requiredFiles());
        byte[] encrypted = ResourceImportTest.encrypt(zip);
        String digest = ResourceImportTest.hash(encrypted);
        var progress = new java.util.ArrayList<ResourceDownloadCache.Stage>();
        assertTrue(CloudUiAssets.install(encrypted, TestPackages.KEY, digest, () -> true,
                value -> progress.add(value.stage())));
        assertTrue(CloudUiAssets.installed(digest));
        assertArrayEquals("font".getBytes(StandardCharsets.UTF_8),
                CloudUiAssets.open("font/phigros_title_cjk.ttf").readAllBytes());
        assertArrayEquals("wallpaper".getBytes(StandardCharsets.UTF_8),
                CloudUiAssets.path("wallpapers/default_1123.png").toFile().exists()
                        ? Files.readAllBytes(CloudUiAssets.path("wallpapers/default_1123.png")) : null);
        assertTrue(progress.contains(ResourceDownloadCache.Stage.APPLYING));
        assertTrue(progress.contains(ResourceDownloadCache.Stage.READY));
    }

    @Test void rejectsWrongDigestCancellationAndUnsafeArchiveWithoutPublishing() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] encrypted = ResourceImportTest.encrypt(archive(requiredFiles()));
        String digest = ResourceImportTest.hash(encrypted);
        assertFalse(CloudUiAssets.install(encrypted, TestPackages.KEY, "0".repeat(64), () -> true, ignored -> {}));
        assertFalse(CloudUiAssets.install(encrypted, TestPackages.KEY, digest, () -> false, ignored -> {}));
        Map<String, byte[]> unsafe = requiredFiles();
        unsafe.put("../escape.ttf", new byte[]{1});
        byte[] unsafeEncrypted = ResourceImportTest.encrypt(archive(unsafe));
        assertFalse(CloudUiAssets.install(unsafeEncrypted, TestPackages.KEY,
                ResourceImportTest.hash(unsafeEncrypted), () -> true, ignored -> {}));
        assertFalse(CloudUiAssets.installed(digest));
        assertFalse(Files.exists(root.resolve(digest)));
    }

    @Test void rejectsAFileChangedAfterInstallation() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] encrypted = ResourceImportTest.encrypt(archive(requiredFiles()));
        String digest = ResourceImportTest.hash(encrypted);
        assertTrue(CloudUiAssets.install(encrypted, TestPackages.KEY, digest, () -> true, ignored -> {}));
        Path cached = CloudUiAssets.path("font/phigros_title_cjk.ttf");
        assertNotNull(cached);
        Files.writeString(cached, "changed", StandardCharsets.UTF_8);
        assertFalse(CloudUiAssets.verifyCachedForTests());
        assertFalse(CloudUiAssets.installed(digest));
        assertFalse(CloudUiAssets.has("font/phigros_title_cjk.ttf"));
    }

    @Test void repeatedPathLookupsNeverProbeFilesystemMetadata() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] encrypted = ResourceImportTest.encrypt(archive(requiredFiles()));
        String digest = ResourceImportTest.hash(encrypted);
        assertTrue(CloudUiAssets.install(encrypted, TestPackages.KEY, digest, () -> true, ignored -> {}));

        long before = CloudUiAssets.metadataProbeCountForTests();
        for (int i = 0; i < 10_000; i++) {
            assertNotNull(CloudUiAssets.path("font/modernui/source-han-sans-cn-medium.otf"));
        }
        assertEquals(before, CloudUiAssets.metadataProbeCountForTests(),
                "GUI/font readiness lookups must use the validated manifest cache");
    }

    @Test void routineResourcePollingDoesNotWaitForTheInstallAndVerificationMonitor() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        Thread verifier = new Thread(() -> {
            synchronized (CloudUiAssets.class) {
                entered.countDown();
                try { release.await(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        });
        verifier.start();
        assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS));
        try {
            assertTimeoutPreemptively(java.time.Duration.ofMillis(500), () -> CloudUiAssets.tick(null),
                    "every client tick must remain responsive while the worker decrypts/unzips/verifies assets");
        } finally {
            release.countDown();
            verifier.join(2_000);
        }
    }

    @Test void availabilityQueriesDoNotRehashTheInstalledBundle() throws Exception {
        String source = Files.readString(Path.of("src/main/java/cn/oleda/find/CloudUiAssets.java"));
        int start = source.indexOf("public static boolean installed(String sha)");
        int end = source.indexOf("public static boolean has(", start);
        assertTrue(start >= 0 && end > start, "installed(String) must remain a dedicated availability query");
        String installed = source.substring(start, end);
        assertFalse(installed.contains("validComplete(dir, sha, true)"),
                "Availability checks run from the render path and must use the cached fast index");
    }

    @Test void cachedInstallChecksCancellationAgainBeforeChangingThePublishedProof() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] first = ResourceImportTest.encrypt(archive(requiredFiles()));
        String firstSha = ResourceImportTest.hash(first);
        byte[] second = ResourceImportTest.encrypt(archive(requiredFiles()));
        String secondSha = ResourceImportTest.hash(second);
        assertTrue(CloudUiAssets.install(second, TestPackages.KEY, secondSha, () -> true, ignored -> {}));
        assertTrue(CloudUiAssets.install(first, TestPackages.KEY, firstSha, () -> true, ignored -> {}));
        long generation = CloudUiAssets.generation();
        var checks = new java.util.concurrent.atomic.AtomicInteger();

        assertFalse(CloudUiAssets.install(second, TestPackages.KEY, secondSha,
                () -> checks.incrementAndGet() <= 2, ignored -> {}));
        assertTrue(CloudUiAssets.installed(firstSha));
        assertEquals(generation, CloudUiAssets.generation());
        assertNotNull(CloudUiAssets.path("font/phigros_title_cjk.ttf"));
    }

    @Test void prepareAndCloseNeverChangeThePublishedFilesProofOrGeneration() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] old = ResourceImportTest.encrypt(archive(requiredFiles()));
        assertTrue(CloudUiAssets.install(old, TestPackages.KEY, ResourceImportTest.hash(old),
                () -> true, ignored -> {}));
        Path published = CloudUiAssets.path("font/phigros_title_cjk.ttf");
        long generation = CloudUiAssets.generation();
        Map<String, byte[]> changed = requiredFiles();
        changed.put("assets/oleda/font/phigros_title_cjk.ttf", "replacement".getBytes(StandardCharsets.UTF_8));
        byte[] next = ResourceImportTest.encrypt(archive(changed));
        String nextSha = ResourceImportTest.hash(next);
        var progress = new java.util.ArrayList<ResourceDownloadCache.Stage>();

        try (var prepared = CloudUiAssets.prepare(next, TestPackages.KEY, nextSha, () -> true,
                value -> progress.add(value.stage()))) {
            assertEquals(published, CloudUiAssets.path("font/phigros_title_cjk.ttf"));
            assertArrayEquals("font".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(published));
            assertEquals(generation, CloudUiAssets.generation());
            assertFalse(CloudUiAssets.installed(nextSha));
            assertFalse(Files.exists(root.resolve(nextSha)));
            assertFalse(progress.contains(ResourceDownloadCache.Stage.READY));
        }
        assertEquals(generation, CloudUiAssets.generation());
        assertTrue(CloudUiAssets.verifyCachedForTests());
        try (var files = Files.list(root)) { assertEquals(1, files.count()); }
    }

    @Test void preparingAnExistingCacheDoesNotReplaceTheCurrentProof() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] first = ResourceImportTest.encrypt(archive(requiredFiles()));
        String firstSha = ResourceImportTest.hash(first);
        Map<String, byte[]> changed = requiredFiles();
        changed.put("assets/oleda/font/phigros_title_cjk.ttf", "cached".getBytes(StandardCharsets.UTF_8));
        byte[] second = ResourceImportTest.encrypt(archive(changed));
        String secondSha = ResourceImportTest.hash(second);
        assertTrue(CloudUiAssets.install(second, TestPackages.KEY, secondSha, () -> true, ignored -> {}));
        assertTrue(CloudUiAssets.install(first, TestPackages.KEY, firstSha, () -> true, ignored -> {}));
        Path published = CloudUiAssets.path("font/phigros_title_cjk.ttf");
        long generation = CloudUiAssets.generation();

        try (var prepared = CloudUiAssets.prepare(second, TestPackages.KEY, secondSha, () -> true, ignored -> {})) {
            assertEquals(published, CloudUiAssets.path("font/phigros_title_cjk.ttf"));
            assertTrue(CloudUiAssets.installed(firstSha));
            assertEquals(generation, CloudUiAssets.generation());
            long probes = CloudUiAssets.metadataProbeCountForTests();
            assertTrue(prepared.commit(() -> true));
            assertEquals(probes, CloudUiAssets.metadataProbeCountForTests(), "commit must use the prepared proof");
            assertTrue(CloudUiAssets.installed(secondSha));
        }
        assertArrayEquals("cached".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(CloudUiAssets.path("font/phigros_title_cjk.ttf")));
    }

    @Test void cancelledOrStaleCommitDoesNotPublishPreparedUiAssets() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] first = ResourceImportTest.encrypt(archive(requiredFiles()));
        byte[] second = ResourceImportTest.encrypt(archive(requiredFiles()));
        String secondSha = ResourceImportTest.hash(second);
        try (var cancelled = CloudUiAssets.prepare(second, TestPackages.KEY, secondSha, () -> true, ignored -> {})) {
            long generation = CloudUiAssets.generation();
            assertFalse(CloudUiAssets.commit(cancelled, () -> false));
            assertEquals(generation, CloudUiAssets.generation());
            assertFalse(Files.exists(root.resolve(secondSha)));
        }
        try (var stale = CloudUiAssets.prepare(second, TestPackages.KEY, secondSha, () -> true, ignored -> {})) {
            assertTrue(CloudUiAssets.install(first, TestPackages.KEY, ResourceImportTest.hash(first),
                    () -> true, ignored -> {}));
            long generation = CloudUiAssets.generation();
            assertFalse(stale.commit(() -> true));
            assertEquals(generation, CloudUiAssets.generation());
            assertTrue(CloudUiAssets.installed(ResourceImportTest.hash(first)));
        }
    }

    @Test void rollbackRestoresPublishedProofAndTheExactReplacedCacheBytes() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] old = ResourceImportTest.encrypt(archive(requiredFiles()));
        String oldSha = ResourceImportTest.hash(old);
        assertTrue(CloudUiAssets.install(old, TestPackages.KEY, oldSha, () -> true, ignored -> {}));
        byte[] next = ResourceImportTest.encrypt(archive(requiredFiles()));
        String nextSha = ResourceImportTest.hash(next);
        Path target = root.resolve(nextSha);
        Files.createDirectories(target);
        byte[] rejectedBytes = new byte[]{9, 4, 7};
        Files.write(target.resolve("previous-cache"), rejectedBytes);
        Path oldPath = CloudUiAssets.path("font/phigros_title_cjk.ttf");

        try (var prepared = CloudUiAssets.prepare(next, TestPackages.KEY, nextSha, () -> true, ignored -> {})) {
            assertArrayEquals(rejectedBytes, Files.readAllBytes(target.resolve("previous-cache")));
            assertTrue(prepared.commit(() -> true));
            long committedGeneration = CloudUiAssets.generation();
            assertTrue(CloudUiAssets.installed(nextSha));
            prepared.rollback();
            assertTrue(CloudUiAssets.installed(oldSha));
            assertEquals(oldPath, CloudUiAssets.path("font/phigros_title_cjk.ttf"));
            assertTrue(CloudUiAssets.generation() > committedGeneration, "rollback must invalidate readers without reusing a generation");
            assertArrayEquals(rejectedBytes, Files.readAllBytes(target.resolve("previous-cache")));
            assertTrue(CloudUiAssets.verifyCachedForTests());
        }
    }

    @Test void invalidPreparationThrowsWithoutRejectingTheInstalledProof() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] encrypted = ResourceImportTest.encrypt(archive(requiredFiles()));
        String sha = ResourceImportTest.hash(encrypted);
        assertTrue(CloudUiAssets.install(encrypted, TestPackages.KEY, sha, () -> true, ignored -> {}));
        long generation = CloudUiAssets.generation();
        Map<String, byte[]> incomplete = requiredFiles();
        incomplete.remove("assets/oleda/font/phigros_title.ttf");
        byte[] invalid = ResourceImportTest.encrypt(archive(incomplete));
        assertThrows(java.io.IOException.class, () -> CloudUiAssets.prepare(invalid, TestPackages.KEY,
                ResourceImportTest.hash(invalid), () -> true, ignored -> {}));
        assertEquals(generation, CloudUiAssets.generation());
        assertTrue(CloudUiAssets.installed(sha));
        try (var files = Files.list(root)) { assertEquals(1, files.count()); }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void publicationRetriesATransientWindowsHandleBeforePublishing() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] encrypted = ResourceImportTest.encrypt(archive(requiredFiles()));
        String sha = ResourceImportTest.hash(encrypted);
        var retried = new java.util.concurrent.CountDownLatch(1);
        var released = new java.util.concurrent.CountDownLatch(1);
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        try (var prepared = CloudUiAssets.prepare(encrypted, TestPackages.KEY, sha, () -> true, ignored -> {})) {
            var staged = CloudUiAssets.Prepared.class.getDeclaredField("staged");
            staged.setAccessible(true);
            Path directory = (Path) staged.get(prepared);
            var handle = java.nio.channels.FileChannel.open(directory.resolve("assets/oleda/font/phigros_title.ttf"),
                    java.nio.file.StandardOpenOption.READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE);
            var commit = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return prepared.commit(() -> {
                        if (checks.incrementAndGet() == 3) {
                            retried.countDown();
                            try { return released.await(5, java.util.concurrent.TimeUnit.SECONDS); }
                            catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                return false;
                            }
                        }
                        return true;
                    });
                } catch (java.io.IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
            });
            boolean observedRetry;
            try { observedRetry = retried.await(5, java.util.concurrent.TimeUnit.SECONDS); }
            finally {
                handle.close();
                released.countDown();
            }
            assertTrue(commit.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(observedRetry, "the real no-delete-share handle must force a failed first rename");
        }
        assertTrue(CloudUiAssets.installed(sha));
        assertTrue(CloudUiAssets.verifyCachedForTests());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void cancellationDuringAWindowsRenameRetryCannotPublishThePreparedProof() throws Exception {
        Path root = temp.resolve("cache");
        CloudUiAssets.useRootForTests(root);
        byte[] encrypted = ResourceImportTest.encrypt(archive(requiredFiles()));
        String sha = ResourceImportTest.hash(encrypted);
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        try (var prepared = CloudUiAssets.prepare(encrypted, TestPackages.KEY, sha, () -> true, ignored -> {})) {
            var staged = CloudUiAssets.Prepared.class.getDeclaredField("staged");
            staged.setAccessible(true);
            Path directory = (Path) staged.get(prepared);
            long generation = CloudUiAssets.generation();
            try (var handle = java.nio.channels.FileChannel.open(directory.resolve("assets/oleda/font/phigros_title.ttf"),
                    java.nio.file.StandardOpenOption.READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)) {
                assertThrows(java.io.InterruptedIOException.class,
                        () -> prepared.commit(() -> checks.incrementAndGet() < 3));
                assertEquals(3, checks.get());
                assertFalse(CloudUiAssets.installed(sha));
                assertEquals(generation, CloudUiAssets.generation());
                assertFalse(Files.exists(root.resolve(sha)));
            }
        }
    }

    private static Map<String, byte[]> requiredFiles() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("assets/oleda/font/phigros_title_cjk.ttf", "font".getBytes(StandardCharsets.UTF_8));
        files.put("assets/oleda/font/phigros_title.ttf", "title".getBytes(StandardCharsets.UTF_8));
        files.put("assets/oleda/font/modernui/inter-frozen-medium.otf", "inter".getBytes(StandardCharsets.UTF_8));
        files.put("assets/oleda/font/modernui/muii18ncompat.ttf", "compat".getBytes(StandardCharsets.UTF_8));
        files.put("assets/oleda/font/modernui/source-han-sans-cn-medium.otf", "source".getBytes(StandardCharsets.UTF_8));
        files.put("assets/oleda/font/white_space/selawik_light.ttf", "light".getBytes(StandardCharsets.UTF_8));
        files.put("assets/oleda/font/white_space/selawik_semilight.ttf", "semi".getBytes(StandardCharsets.UTF_8));
        files.put("assets/oleda/wallpapers/default_1123.png", "wallpaper".getBytes(StandardCharsets.UTF_8));
        files.put("assets/oleda/textures/gui/structure_side.png", "structure".getBytes(StandardCharsets.UTF_8));
        return files;
    }

    private static byte[] archive(Map<String, byte[]> files) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
