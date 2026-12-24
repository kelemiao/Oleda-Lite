package cn.oleda.find;

import cn.oleda.find.resources.ResourceDownloadCache;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import net.minecraft.client.Minecraft;

/**
 * Authenticated large fonts and UI art. The mod ships only 256x256 fallbacks;
 * the signed resource bundle supplies the full assets after server authorization.
 */
public final class CloudUiAssets {
    private static final long MAX_BUNDLE_BYTES = 64L * 1024 * 1024;
    private static final int MAX_ENTRY_BYTES = 24 * 1024 * 1024;
    private static final long MAX_MANIFEST_BYTES = 1024L * 1024;
    private static final String MANIFEST = ".manifest.json";
    /** 目录名和清单里的摘要都是 64 位小写十六进制;字体就绪检查每拍会跑十几次,正则只编译一次。 */
    private static final Pattern SHA256_HEX = Pattern.compile("[a-f0-9]{64}");
    private static final Set<String> ALLOWED = Set.of(
            "assets/oleda/font/phigros_title_cjk.ttf",
            "assets/oleda/font/phigros_title.ttf",
            "assets/oleda/font/modernui/inter-frozen-medium.otf",
            "assets/oleda/font/modernui/muii18ncompat.ttf",
            "assets/oleda/font/modernui/source-han-sans-cn-medium.otf",
            "assets/oleda/font/white_space/selawik_light.ttf",
            "assets/oleda/font/white_space/selawik_semilight.ttf",
            "assets/oleda/wallpapers/default_1123.png",
            "assets/oleda/textures/gui/structure_side.png");
    private static final Set<String> REQUIRED = Set.of(
            "assets/oleda/font/phigros_title_cjk.ttf",
            "assets/oleda/font/phigros_title.ttf",
            "assets/oleda/font/modernui/inter-frozen-medium.otf",
            "assets/oleda/font/modernui/muii18ncompat.ttf",
            "assets/oleda/font/modernui/source-han-sans-cn-medium.otf",
            "assets/oleda/font/white_space/selawik_light.ttf",
            "assets/oleda/font/white_space/selawik_semilight.ttf",
            "assets/oleda/wallpapers/default_1123.png",
            "assets/oleda/textures/gui/structure_side.png");
    private static final Set<String> FONTS = REQUIRED.stream()
            .filter(path -> path.startsWith("assets/oleda/font/"))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    private record Asset(String sha256, long size, long modified) {}
    private record Proof(Path directory, String bundleSha, Map<String, Asset> assets, boolean verified) {}

    private static Path testRoot;
    private static Path testDirectory;
    private static volatile Path activeDir;
    private static volatile String activeSha;
    private static volatile long resourceGeneration;
    private static volatile long fontGeneration;
    private static long publicationEpoch;

    /** Changes only when the published resources change, never for metadata polling. */
    public static long generation() {
        return resourceGeneration;
    }
    public static long fontGeneration() { return fontGeneration; }
    private static volatile Proof proof;
    private static volatile Proof fontProof;
    private static volatile Path rejectedDir;
    private static volatile String reloadedSha;
    private static volatile boolean reloading;
    private static long reloadRetryAt;
    private static volatile CompletableFuture<Void> verification;
    private static long verificationGeneration;
    private static long nextMetadataCheckAt;
    private static final long METADATA_CHECK_INTERVAL_NS = TimeUnit.SECONDS.toNanos(30);
    private static final LongAdder METADATA_PROBES = new LongAdder();
    private static final ExecutorService VERIFY = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Oleda-ui-assets-verify");
        thread.setDaemon(true);
        return thread;
    });

    private CloudUiAssets() {}

    public static Path cacheRoot() {
        if (testRoot != null) return testRoot;
        String override = System.getProperty("oleda.cloudAssets.cache");
        return override == null
                ? Path.of(System.getProperty("user.home"), ".oleda", "cache", "ui-assets-v1")
                : Path.of(override);
    }

    public static synchronized void warmUp() {
        warmUp(true);
    }

    /**
     * @param fullVerify false = only the manifest, sizes and mtimes are checked (the player
     *        turned the per-launch integrity check off); the bytes are then not hashed.
     */
    public static synchronized void warmUp(boolean fullVerify) {
        // Build a cheap manifest/size/mtime index first, then verify the actual
        // bytes off-thread. Render-path availability checks must stay O(1).
        Path root = currentDirectory();
        if (root != null) {
            activeDir = root;
            activeSha = root.getFileName().toString();
            reloadedSha = activeSha;
            resourceGeneration++;
            if (fontProof == null) fontGeneration++;
            publicationEpoch++;
            verifyInBackground(root, activeSha, fullVerify);
        }
        Path fonts = cacheRoot().resolve("fonts");
        long epoch = publicationEpoch;
        VERIFY.execute(() -> warmUpFonts(fonts, epoch));
    }

    private static void warmUpFonts(Path root, long epoch) {
        synchronized (CloudUiAssets.class) {
            if (epoch != publicationEpoch || fontProof != null) return;
        }
        if (!Files.isDirectory(root)) return;
        try {
            java.util.List<Path> candidates;
            try (var files = Files.list(root)) {
                candidates = files.filter(path -> SHA256_HEX.matcher(path.getFileName().toString()).matches())
                        .sorted(Comparator.comparing(CloudUiAssets::modified).reversed()).toList();
            }
            for (Path candidate : candidates) {
                synchronized (CloudUiAssets.class) {
                    if (epoch != publicationEpoch || fontProof != null) return;
                }
                Proof checked = readCompleteProof(candidate, candidate.getFileName().toString(), true);
                if (checked == null) continue;
                synchronized (CloudUiAssets.class) {
                    if (epoch != publicationEpoch || fontProof != null) return;
                    fontProof = checked;
                    publicationEpoch++;
                    resourceGeneration++;
                    fontGeneration++;
                }
                return;
            }
        } catch (IOException ignored) { }
    }

    public static boolean fontsInstalled(String sha) {
        Proof current = fontProof;
        return current != null && current.verified() && current.bundleSha().equals(sha);
    }

    public static boolean installed(String sha) {
        if (sha == null || !SHA256_HEX.matcher(sha).matches()) return false;
        Path dir = cacheRoot().resolve(sha);
        Path root = cachedDirectoryWithoutIo();
        return dir.equals(root);
    }

    public static boolean has(String relative) {
        return path(relative) != null;
    }

    public static Path path(String relative) {
        if (relative == null || relative.isBlank() || relative.contains("..")
                || relative.startsWith("/") || relative.contains("\\")) return null;
        String entry = "assets/oleda/" + relative;
        if (!ALLOWED.contains(entry)) return null;
        Proof fonts = fontProof;
        if (fonts != null && fonts.assets().containsKey(entry)) return fonts.directory().resolve(entry);
        Path test = testDirectory;
        Path dir = test != null ? test : cachedDirectoryWithoutIo();
        if (dir == null) return null;
        Path file = dir.resolve(entry).normalize();
        if (!file.startsWith(dir)) return null;
        if (test != null) {
            return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) ? file : null;
        }
        // This method is on the GUI/text hot path. The manifest index was
        // validated by warmUp()/install(); never stat or hash a file here.
        // A worker performs metadata checks periodically and rejects the cache
        // if anything changed.
        Proof current = proof;
        if (current == null || !current.directory().equals(dir)) return null;
        Asset expected = current.assets().get(entry);
        return expected == null ? null : file;
    }

    public static InputStream open(String relative) throws IOException {
        Proof fonts = fontProof;
        Asset expected = fonts == null ? null : fonts.assets().get("assets/oleda/" + relative);
        if (expected == null) {
            Path file = path(relative);
            return file == null ? null : Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
        }
        Path file = fonts.directory().resolve("assets/oleda/" + relative);
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes((int) expected.size() + 1);
            if (bytes.length != expected.size() || !expected.sha256().equals(sha256(bytes)))
                throw new IOException("Font cache changed after verification");
            return new ByteArrayInputStream(bytes);
        } catch (IOException failure) {
            rejectFonts(fonts);
            throw failure;
        }
    }

    /** Verify pinned font bytes through the same quarantine boundary as the bundle proof. */
    public static InputStream openVerifiedFont(String relative, int expectedBytes, String expectedSha)
            throws IOException {
        String entry = "assets/oleda/" + relative;
        if (!FONTS.contains(entry) || expectedBytes < 1 || expectedBytes > MAX_ENTRY_BYTES
                || expectedSha == null || !SHA256_HEX.matcher(expectedSha).matches())
            throw new IllegalArgumentException("Invalid pinned font");
        final Path file;
        final Proof fonts;
        final Proof resources;
        synchronized (CloudUiAssets.class) {
            file = path(relative);
            if (file == null) return null;
            fonts = fontProof != null && fontProof.assets().containsKey(entry) ? fontProof : null;
            resources = fonts == null && proof != null
                    && file.equals(proof.directory().resolve(entry)) ? proof : null;
        }
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(expectedBytes + 1);
            if (bytes.length != expectedBytes || !expectedSha.equals(sha256(bytes)))
                throw new IOException("Pinned font cache changed after verification");
            return new ByteArrayInputStream(bytes);
        } catch (IOException failure) {
            synchronized (CloudUiAssets.class) {
                if (fonts != null) rejectFonts(fonts);
                else if (resources != null && proof == resources) reject(resources.directory());
            }
            throw failure;
        }
    }

    /** The independently signed font ciphertext never needs pictures or the structure archive. */
    public static Prepared prepareFonts(byte[] encryptedZip, byte[] key, String expectedSha,
                                        BooleanSupplier active,
                                        Consumer<ResourceDownloadCache.Progress> progress) throws IOException {
        return prepare(encryptedZip, key, expectedSha, active, progress, true);
    }

    /** Validate into private staging. Failure (including cancellation) always throws IOException. */
    public static Prepared prepare(byte[] encryptedZip, byte[] key, String expectedSha,
                                   BooleanSupplier active,
                                   Consumer<ResourceDownloadCache.Progress> progress) throws IOException {
        return prepare(encryptedZip, key, expectedSha, active, progress, false);
    }

    private static Prepared prepare(byte[] encryptedZip, byte[] key, String expectedSha,
                                    BooleanSupplier active,
                                    Consumer<ResourceDownloadCache.Progress> progress,
                                    boolean fontsOnly) throws IOException {
        final long epoch;
        final Path root;
        synchronized (CloudUiAssets.class) {
            epoch = publicationEpoch;
            root = fontsOnly ? cacheRoot().resolve("fonts") : cacheRoot();
        }
        if (expectedSha == null || !SHA256_HEX.matcher(expectedSha).matches()
                || encryptedZip == null || encryptedZip.length < 33
                || encryptedZip.length > MAX_BUNDLE_BYTES + 33 || !active.getAsBoolean())
            throw new InvalidAssets("Invalid or cancelled UI resource package");
        if (!expectedSha.equals(sha256(encryptedZip))) throw new InvalidAssets("UI resource digest mismatch");
        progress.accept(new ResourceDownloadCache.Progress(
                ResourceDownloadCache.Stage.APPLYING, "资源包", 0, -1, 0,
                ResourceDownloadCache.Unit.UNKNOWN, "解密字体与界面资源"));
        byte[] zip;
        try (var decrypted = OfflinePackageCodec.openStream(new ByteArrayInputStream(encryptedZip), key);
             var output = new ByteArrayOutputStream()) {
            decrypted.transferTo(new LimitedOutputStream(output, MAX_BUNDLE_BYTES));
            zip = output.toByteArray();
        } catch (IOException | RuntimeException invalid) {
            throw new InvalidAssets("Invalid encrypted UI resources", invalid);
        }
        if (!active.getAsBoolean()) throw new InvalidAssets("UI resource preparation cancelled");
        Files.createDirectories(root);
        Path target = root.resolve(expectedSha);
        // validComplete mutates the published proof/rejection state. Preparation must not call it.
        Proof cached = readCompleteProof(target, expectedSha, fontsOnly);
        if (cached != null) {
            if (!active.getAsBoolean()) throw new InvalidAssets("UI resource preparation cancelled");
            return new Prepared(root, target, null, cached, epoch, fontsOnly);
        }
        Path temporary = Files.createTempDirectory(root, expectedSha + "-prepared-");
        try {
            Set<String> seen = new HashSet<>();
            Map<String, Asset> assets = new TreeMap<>();
            long total = 0;
            try (var input = new ZipInputStream(new ByteArrayInputStream(zip))) {
                ZipEntry entry;
                while ((entry = input.getNextEntry()) != null) {
                    if (!active.getAsBoolean()) throw new InvalidAssets("UI resource preparation cancelled");
                    if (entry.isDirectory()) continue;
                    String name = entry.getName();
                    if (!(fontsOnly ? FONTS : ALLOWED).contains(name) || !seen.add(name))
                        throw new InvalidAssets("Invalid UI archive entry");
                    byte[] data;
                    try (var captured = new ByteArrayOutputStream()) {
                        input.transferTo(new LimitedOutputStream(captured, MAX_ENTRY_BYTES));
                        data = captured.toByteArray();
                    }
                    total += data.length;
                    if (data.length == 0 || total > MAX_BUNDLE_BYTES) throw new InvalidAssets("UI resource size exceeds limit");
                    Path output = temporary.resolve(name).normalize();
                    if (!output.startsWith(temporary)) throw new InvalidAssets("Unsafe UI resource path");
                    Files.createDirectories(output.getParent());
                    Files.write(output, data, StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                    assets.put(name, new Asset(sha256(data), data.length,
                            Files.getLastModifiedTime(output, LinkOption.NOFOLLOW_LINKS).toMillis()));
                }
            }
            if (!active.getAsBoolean() || !seen.containsAll(fontsOnly ? FONTS : REQUIRED))
                throw new InvalidAssets("Incomplete or cancelled UI resources");
            writeManifest(temporary, expectedSha, assets);
            Files.writeString(temporary.resolve(".complete"), expectedSha,
                    StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            return new Prepared(root, target, temporary,
                    new Proof(target, expectedSha, Map.copyOf(assets), true), epoch, fontsOnly);
        } catch (IOException | RuntimeException failure) {
            try { deleteTree(temporary); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** A prepared proof owns its staging and retains replaced bytes until close, never a session key. */
    public static final class Prepared implements AutoCloseable {
        private final Path root;
        private final Path target;
        private final Path staged;
        private final Proof indexed;
        private final long epoch;
        private final boolean fontsOnly;
        private Proof previousFonts;
        private Path backup;
        private Path previousDir;
        private String previousSha;
        private Proof previousProof;
        private Path previousRejected;
        private String previousReloadedSha;
        private long committedEpoch;
        private boolean previousMoved;
        private boolean replacementMoved;
        private boolean committed;
        private boolean rolledBack;
        private boolean closed;

        private Prepared(Path root, Path target, Path staged, Proof indexed, long epoch, boolean fontsOnly) {
            this.root = root; this.target = target; this.staged = staged;
            this.indexed = indexed; this.epoch = epoch;
            this.fontsOnly = fontsOnly;
        }

        /** Only moves prepared files and publishes their index; no archive parsing or digest work. */
        public boolean commit(BooleanSupplier active) throws IOException {
            synchronized (CloudUiAssets.class) {
                if (closed || committed || rolledBack || !active.getAsBoolean() || epoch != publicationEpoch)
                    return false;
                previousDir = activeDir; previousSha = activeSha; previousProof = proof;
                previousRejected = rejectedDir; previousReloadedSha = reloadedSha;
                previousFonts = fontProof;
                try {
                    if (staged != null) {
                        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                            backup = Files.createTempDirectory(root, target.getFileName() + "-previous-");
                            Files.delete(backup);
                            moveDirectory(target, backup, () -> active.getAsBoolean()
                                    && !Thread.currentThread().isInterrupted() && epoch == publicationEpoch);
                            previousMoved = true;
                        }
                        moveDirectory(staged, target, () -> active.getAsBoolean()
                                && !Thread.currentThread().isInterrupted() && epoch == publicationEpoch);
                        replacementMoved = true;
                    }
                    if (!active.getAsBoolean() || epoch != publicationEpoch) {
                        restoreFiles();
                        rolledBack = true;
                        return false;
                    }
                    verificationGeneration++;
                    if (fontsOnly) {
                        fontProof = indexed;
                        publicationEpoch++;
                        resourceGeneration++;
                        fontGeneration++;
                    } else {
                        proof = indexed;
                        publish(target);
                    }
                    committedEpoch = publicationEpoch;
                    committed = true;
                    return true;
                } catch (IOException | RuntimeException failure) {
                    try { restoreFiles(); } catch (IOException rollback) { failure.addSuppressed(rollback); }
                    throw failure;
                }
            }
        }

        /** Explicit compensation for an aggregate commit that failed before its final publication. */
        public void rollback() throws IOException {
            synchronized (CloudUiAssets.class) {
                if (rolledBack) return;
                if (closed) throw new IOException("UI resource preparation is closed");
                if (committed && committedEpoch != publicationEpoch)
                    throw new IOException("Cannot roll back a superseded UI resource publication");
                restoreFiles();
                if (committed) {
                    verificationGeneration++;
                    if (fontsOnly) fontProof = previousFonts;
                    else {
                        proof = previousProof; activeDir = previousDir; activeSha = previousSha;
                        rejectedDir = previousRejected; reloadedSha = previousReloadedSha;
                    }
                    publicationEpoch++;
                    resourceGeneration++;
                    if (fontsOnly || fontProof == null) fontGeneration++;
                }
                committed = false;
                rolledBack = true;
            }
        }

        private void restoreFiles() throws IOException {
            if (replacementMoved) {
                moveDirectory(target, staged);
                replacementMoved = false;
            }
            if (previousMoved) {
                moveDirectory(backup, target);
                previousMoved = false;
            }
        }

        /** Successful close finalizes a commit; it never rolls one back implicitly. */
        @Override public void close() throws IOException {
            synchronized (CloudUiAssets.class) {
                if (closed) return;
                if (!committed && (replacementMoved || previousMoved))
                    throw new IOException("UI resource recovery is incomplete; retained backup at " + backup);
                if (staged != null && Files.exists(staged, LinkOption.NOFOLLOW_LINKS)) deleteTree(staged);
                if (backup != null && Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) deleteTree(backup);
                closed = true;
            }
        }
    }

    public static boolean commit(Prepared prepared, BooleanSupplier active) throws IOException {
        return prepared.commit(active);
    }

    /** Compatibility wrapper for callers installing a single component. */
    public static boolean install(byte[] encryptedZip, byte[] key, String expectedSha,
                                  BooleanSupplier active,
                                  Consumer<ResourceDownloadCache.Progress> progress) throws IOException {
        try (Prepared prepared = prepare(encryptedZip, key, expectedSha, active, progress)) {
            if (!prepared.commit(active)) return false;
            progress.accept(new ResourceDownloadCache.Progress(
                    ResourceDownloadCache.Stage.READY, "资源包", 1, 1, 0,
                    ResourceDownloadCache.Unit.UNKNOWN, "字体与界面资源已应用"));
            return true;
        } catch (InvalidAssets invalid) {
            return false;
        }
    }

    private static Proof readCompleteProof(Path directory, String sha) {
        return readCompleteProof(directory, sha, false);
    }

    private static Proof readCompleteProof(Path directory, String sha, boolean fontsOnly) {
        try {
            Path complete = directory.resolve(".complete");
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(complete, LinkOption.NOFOLLOW_LINKS)
                    || !sha.equals(Files.readString(complete, StandardCharsets.US_ASCII).trim())) return null;
            return readManifest(directory, sha, true, fontsOnly);
        } catch (IOException | RuntimeException invalid) { return null; }
    }

    private static void moveDirectory(Path source, Path target) throws IOException {
        moveDirectory(source, target, () -> true);
    }

    private static void moveDirectory(Path source, Path target, BooleanSupplier active) throws IOException {
        for (int attempt = 0; ; attempt++) {
            if (!active.getAsBoolean()) throw new java.io.InterruptedIOException("UI resource publication cancelled");
            try {
                try { Files.move(source, target, StandardCopyOption.ATOMIC_MOVE); }
                catch (AtomicMoveNotSupportedException unsupported) { Files.move(source, target); }
                return;
            } catch (java.nio.file.AccessDeniedException denied) {
                // Windows can briefly retain a handle while indexing freshly written fonts.
                if (attempt >= 4) throw denied;
                try { Thread.sleep(10); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("UI resource publication interrupted");
                }
            }
        }
    }

    private static final class InvalidAssets extends IOException {
        private InvalidAssets(String message) { super(message); }
        private InvalidAssets(String message, Throwable cause) { super(message, cause); }
    }

    public static void tick(Minecraft minecraft) {
        if (minecraft == null || !minecraft.isSameThread()) return;
        // Client-thread polling only reads the published index. In particular it
        // must never acquire the monitor held by install()/verifyComplete() I/O.
        Path indexed = cachedDirectoryWithoutIo();
        long now = System.nanoTime();
        Proof fonts = fontProof;
        if ((indexed != null || fonts != null) && now >= nextMetadataCheckAt) {
            nextMetadataCheckAt = now + METADATA_CHECK_INTERVAL_NS;
            if (indexed != null)
                VERIFY.execute(() -> verifyInBackground(indexed, indexed.getFileName().toString(), false));
            if (fonts != null) VERIFY.execute(() -> { if (!proofIntact(fonts)) rejectFonts(fonts); });
        }
        String current = indexed == null ? null : indexed.getFileName().toString();
        if (current == null || current.equals(reloadedSha) || reloading) return;
        if (now < reloadRetryAt) return;
        reloading = true;
        try {
            cn.oleda.find.ResourceReloadCoordinator.request(minecraft).whenComplete((ignored, error) ->
                    minecraft.execute(() -> {
                        if (error == null) reloadedSha = current;
                        else reloadRetryAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                        reloading = false;
                    }));
        } catch (RuntimeException error) {
            reloadRetryAt = now + TimeUnit.SECONDS.toNanos(15);
            reloading = false;
        }
    }

    public static synchronized void resetForTests() {
        verificationGeneration++;
        publicationEpoch++;
        resourceGeneration++;
        fontGeneration++;
        testRoot = null;
        testDirectory = null;
        activeDir = null;
        activeSha = null;
        proof = null;
        fontProof = null;
        rejectedDir = null;
        reloadedSha = null;
        reloading = false;
        reloadRetryAt = 0;
        verification = null;
        nextMetadataCheckAt = 0;
        METADATA_PROBES.reset();
    }

    public static synchronized void useRootForTests(Path root) {
        resetForTests();
        testRoot = root;
        Files.isDirectory(root);
    }

    public static synchronized void useDirectoryForTests(Path root) {
        resetForTests();
        testDirectory = root.toAbsolutePath().normalize();
    }

    private static synchronized Path currentDirectory() {
        return currentDirectory(false);
    }

    /**
     * Index-only lookup for render-path callers. It deliberately performs no
     * filesystem I/O once warmUp() has published the manifest proof.
     */
    private static Path cachedDirectoryWithoutIo() {
        Path remembered = activeDir;
        String sha = activeSha;
        Proof current = proof;
        if (remembered == null || sha == null || current == null
                || remembered.equals(rejectedDir)
                || !current.directory().equals(remembered)
                || !current.bundleSha().equals(sha)) return null;
        return remembered;
    }

    private static synchronized Path currentDirectory(boolean fullVerify) {
        Path remembered = activeDir;
        String sha = activeSha;
        if (!fullVerify && remembered != null && remembered.equals(cachedDirectoryWithoutIo())) {
            return remembered;
        }
        if (remembered != null && sha != null && validComplete(remembered, sha, fullVerify)) {
            return remembered;
        }
        Path root = cacheRoot();
        if (!Files.isDirectory(root)) {
            activeDir = null;
            activeSha = null;
            return null;
        }
        try (var files = Files.list(root)) {
            var candidates = files.filter(Files::isDirectory)
                    .filter(dir -> SHA256_HEX.matcher(dir.getFileName().toString()).matches())
                    .iterator();
            Path selected = null;
            Proof selectedProof = null;
            while (candidates.hasNext()) {
                Path candidate = candidates.next();
                if (!validComplete(candidate, candidate.getFileName().toString(), fullVerify)) continue;
                Proof candidateProof = proof;
                if (selected == null || modified(candidate).compareTo(modified(selected)) > 0) {
                    selected = candidate;
                    selectedProof = candidateProof;
                }
            }
            proof = selectedProof;
            activeDir = selected;
            activeSha = selected == null ? null : selected.getFileName().toString();
            return selected;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static void publish(Path directory) {
        publicationEpoch++;
        boolean changed = !directory.equals(activeDir);
        activeDir = directory;
        activeSha = directory.getFileName().toString();
        rejectedDir = null;
        // Publish the generation after its paths, so readers can never capture
        // the new token while builders are still seeing the previous files.
        if (changed) {
            resourceGeneration++;
            if (fontProof == null) fontGeneration++;
        }
    }

    private static boolean validComplete(Path directory, String sha, boolean fullVerify) {
        if (directory == null || sha == null || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            return false;
        if (directory.equals(rejectedDir)) return false;
        Proof remembered = proof;
        if (remembered != null && remembered.directory().equals(directory)
                && remembered.bundleSha().equals(sha)) {
            if (!proofIntact(remembered)) {
                reject(directory);
                return false;
            }
            if (!fullVerify || remembered.verified()) return true;
        }
        Path complete = directory.resolve(".complete");
        try {
            if (!Files.isRegularFile(complete, LinkOption.NOFOLLOW_LINKS)
                    || !sha.equals(Files.readString(complete, StandardCharsets.US_ASCII).trim())) {
                reject(directory);
                return false;
            }
            Proof indexed = readManifest(directory, sha, fullVerify);
            if (indexed == null) {
                reject(directory);
                return false;
            }
            proof = indexed;
            return true;
        } catch (IOException | RuntimeException ignored) {
            reject(directory);
            return false;
        }
    }

    private static Proof readManifest(Path directory, String sha, boolean verifyDigests) throws IOException {
        return readManifest(directory, sha, verifyDigests, false);
    }

    private static Proof readManifest(Path directory, String sha, boolean verifyDigests, boolean fontsOnly) throws IOException {
        Path manifest = directory.resolve(MANIFEST);
        if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)
                || Files.size(manifest) < 2 || Files.size(manifest) > MAX_MANIFEST_BYTES) return null;
        JsonObject root = JsonParser.parseString(Files.readString(manifest, StandardCharsets.UTF_8))
                .getAsJsonObject();
        if (root.get("version").getAsInt() != 1
                || !sha.equals(root.get("bundleSha256").getAsString())
                || !root.get("files").isJsonArray()) return null;
        JsonArray listed = root.getAsJsonArray("files");
        Map<String, Asset> assets = new LinkedHashMap<>();
        for (JsonElement value : listed) {
            if (!value.isJsonObject()) return null;
            JsonObject item = value.getAsJsonObject();
            String name = item.get("path").getAsString();
            long size = item.get("size").getAsLong();
            String digest = item.get("sha256").getAsString();
            if (!(fontsOnly ? FONTS : ALLOWED).contains(name) || assets.containsKey(name)
                    || size < 1 || size > MAX_ENTRY_BYTES
                    || !SHA256_HEX.matcher(digest).matches()) return null;
            Path file = directory.resolve(name).normalize();
            if (!file.startsWith(directory)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(file) != size) return null;
            if (verifyDigests) {
                byte[] data = Files.readAllBytes(file);
                if (data.length != size || !digest.equals(sha256(data))) return null;
            }
            assets.put(name, new Asset(digest, size,
                    Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis()));
        }
        return assets.keySet().containsAll(fontsOnly ? FONTS : REQUIRED)
                ? new Proof(directory, sha, Map.copyOf(assets), verifyDigests) : null;
    }

    private static void writeManifest(Path directory, String sha, Map<String, Asset> assets)
            throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        root.addProperty("bundleSha256", sha);
        JsonArray files = new JsonArray();
        for (Map.Entry<String, Asset> value : assets.entrySet()) {
            JsonObject item = new JsonObject();
            item.addProperty("path", value.getKey());
            item.addProperty("size", value.getValue().size());
            item.addProperty("sha256", value.getValue().sha256());
            files.add(item);
        }
        root.add("files", files);
        Files.writeString(directory.resolve(MANIFEST), root.toString(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
    }

    private static boolean sameMetadata(Path file, Asset expected) {
        METADATA_PROBES.increment();
        try {
            return Files.size(file) == expected.size()
                    && Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis()
                    == expected.modified();
        } catch (IOException ignored) {
            return false;
        }
    }

    private static void reject(Path directory) {
        if (directory != null) rejectedDir = directory;
        Proof current = proof;
        if (current != null && current.directory().equals(directory)) proof = null;
        if (directory != null && directory.equals(activeDir)) {
            publicationEpoch++;
            resourceGeneration++;
            if (fontProof == null) fontGeneration++;
            activeDir = null;
            activeSha = null;
            reloadedSha = null;
        }
    }

    private static synchronized void rejectFonts(Proof rejected) {
        if (fontProof != rejected) return;
        fontProof = null;
        publicationEpoch++;
        resourceGeneration++;
        fontGeneration++;
    }

    private static boolean proofIntact(Proof candidate) {
        for (Map.Entry<String, Asset> item : candidate.assets().entrySet()) {
            Path file = candidate.directory().resolve(item.getKey()).normalize();
            if (!file.startsWith(candidate.directory()) || !sameMetadata(file, item.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static synchronized void verifyInBackground(Path directory, String sha, boolean fullVerify) {
        if (verification != null && !verification.isDone()) return;
        long generation = ++verificationGeneration;
        verification = CompletableFuture.runAsync(() -> {
            boolean verified = verifyComplete(directory, sha, fullVerify);
            synchronized (CloudUiAssets.class) {
                if (generation != verificationGeneration) return;
                if (!verified && directory.equals(activeDir)) reject(directory);
            }
            System.out.println(verified
                    ? (fullVerify ? "[Oleda][ui-assets] 后台完整性校验完成"
                            : "[Oleda][ui-assets] 后台文件状态巡检完成")
                    : (fullVerify ? "[Oleda][ui-assets] 后台完整性校验失败，缓存已隔离"
                            : "[Oleda][ui-assets] 后台文件状态巡检失败，缓存已隔离"));
        }, VERIFY).whenComplete((ignored, error) -> {
            synchronized (CloudUiAssets.class) {
                if (generation == verificationGeneration) verification = null;
            }
            if (error != null) {
                System.out.println("[Oleda][ui-assets] 后台完整性校验异常: "
                        + error.getClass().getSimpleName());
            }
        });
    }

    /** Worker-only validation. Render callers never enter this method. */
    private static synchronized boolean verifyComplete(Path directory, String sha, boolean fullVerify) {
        Proof remembered = proof;
        if (remembered == null || !remembered.directory().equals(directory)
                || !remembered.bundleSha().equals(sha)) {
            return validComplete(directory, sha, fullVerify);
        }
        if (!proofIntact(remembered)) {
            reject(directory);
            return false;
        }
        if (!fullVerify && remembered.verified()) return true;
        Proof indexed;
        try {
            indexed = readManifest(directory, sha, fullVerify);
        } catch (IOException | RuntimeException ignored) {
            reject(directory);
            return false;
        }
        if (indexed == null) {
            reject(directory);
            return false;
        }
        if (!fullVerify && remembered.verified()) {
            indexed = new Proof(indexed.directory(), indexed.bundleSha(), indexed.assets(), true);
        }
        proof = indexed;
        return true;
    }

    static long metadataProbeCountForTests() {
        return METADATA_PROBES.sum();
    }

    static boolean verifyCachedForTests() {
        Path directory = activeDir;
        String sha = activeSha;
        return directory != null && sha != null && verifyComplete(directory, sha, true);
    }

    private static String sha256(byte[] data) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void deleteTree(Path directory) throws IOException {
        try (var files = Files.walk(directory)) {
            files.sorted(Comparator.reverseOrder()).forEach(file -> {
                try { Files.deleteIfExists(file); }
                catch (IOException failure) { throw new DeleteFailure(failure); }
            });
        } catch (DeleteFailure failure) {
            throw failure.cause;
        }
    }

    private static final class DeleteFailure extends RuntimeException {
        private final IOException cause;
        private DeleteFailure(IOException cause) {
            super(cause);
            this.cause = cause;
        }
    }

    private static java.nio.file.attribute.FileTime modified(Path path) {
        try {
            return Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException ignored) {
            return java.nio.file.attribute.FileTime.fromMillis(0);
        }
    }

    private static final class LimitedOutputStream extends java.io.FilterOutputStream {
        private final long maximum;
        private long written;

        LimitedOutputStream(java.io.OutputStream output, long maximum) {
            super(output);
            this.maximum = maximum;
        }

        @Override public void write(int value) throws IOException {
            if (++written > maximum) throw new IOException("Cloud UI asset exceeds its limit");
            out.write(value);
        }

        @Override public void write(byte[] data, int offset, int length) throws IOException {
            if ((written += length) > maximum) throw new IOException("Cloud UI asset exceeds its limit");
            out.write(data, offset, length);
        }
    }
}
