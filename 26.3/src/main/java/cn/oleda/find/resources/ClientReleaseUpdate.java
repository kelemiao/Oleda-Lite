package cn.oleda.find.resources;

import cn.oleda.find.secure.SecureSession;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;
import java.util.Map;
import java.util.HashMap;
import java.util.Locale;

/** Check official release feeds only while the current server session is authorized. */
public final class ClientReleaseUpdate {
    private static final URI FEED = URI.create("https://api.github.com/repos/kelemiao/oleda/releases?per_page=12");
    private static final URI GITEE_FEED = URI.create(
            "https://gitee.com/api/v5/repos/kelemiao/oleda-resources/releases?page=1&per_page=20");
    private static final URI SERVER_MANIFEST = URI.create("https://edge.olela.online/oleda-client-release.json");
    private static final String PACK_ID = "oleda-versionpack";
    private static final long CHECK_INTERVAL = Duration.ofMinutes(20).toNanos();
    private static final long MAX_BYTES = 96L * 1024 * 1024;
    private static CompletableFuture<Void> check;
    private static long nextCheck;
    private static String etag;
    private static volatile ResourceDownloadCache.Progress progress;
    private static volatile boolean staged;
    private static volatile long noticeUntil;
    private static volatile int noticeConnection;
    private static volatile boolean visibleProgress = true;

    private ClientReleaseUpdate() {}

    public static ResourceDownloadCache.Progress progress() {
        return visibleProgress && SecureSession.hasSession()
                && noticeConnection == SecureSession.resourceConnection()
                && (noticeUntil == 0 || System.nanoTime() < noticeUntil) ? progress : null;
    }

    public static void tick() {
        if (!SecureSession.hasSession() || staged || check != null && !check.isDone()) return;
        long now = System.nanoTime();
        if (nextCheck != 0 && now < nextCheck) return;
        nextCheck = now + CHECK_INTERVAL + ThreadLocalRandom.current().nextLong(TimeUnit.MINUTES.toNanos(2));
        int connection = SecureSession.resourceConnection();
        // 检查更新会连带把整个新包下下来,是阻塞 I/O:放专用线程,不占 ForkJoinPool.commonPool()
        check = CompletableFuture.runAsync(() -> check(connection), BlockingIo.pool());
    }

    private record Installed(Path path, String id, Version version, Map<String, Version> environment) {}
    record Source(String name, URI uri) {}
    record Asset(Version version, String name, List<Source> sources, long bytes, String digest,
                 boolean encrypted) {
        Asset(Version version, String name, List<Source> sources, long bytes, String digest) {
            this(version, name, sources, bytes, digest, false);
        }

        Asset(Version version, String name, URI uri, long bytes, String digest) {
            this(version, name, List.of(new Source("GitHub", uri)), bytes, digest, false);
        }

        URI uri() {
            return sources.getFirst().uri();
        }
    }

    private static Installed installed() throws IOException {
        var loader = FabricLoader.getInstance();
        var mod = loader.getModContainer(PACK_ID).or(() -> loader.getModContainer("oleda")).orElse(null);
        if (mod == null || mod.getOrigin().getKind() != ModOrigin.Kind.PATH
                || mod.getOrigin().getPaths().size() != 1) return null;
        Path source = mod.getOrigin().getPaths().getFirst();
        Path mods = loader.getGameDir().resolve("mods");
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                || !Files.isSameFile(source.toAbsolutePath().getParent(), mods)) return null;
        var environment = new HashMap<String, Version>();
        for (var loaded : loader.getAllMods())
            environment.put(loaded.getMetadata().getId(), loaded.getMetadata().getVersion());
        return new Installed(source.toRealPath(), mod.getMetadata().getId(), mod.getMetadata().getVersion(),
                Map.copyOf(environment));
    }

    private static boolean active(int connection) {
        return SecureSession.hasSession() && connection == SecureSession.resourceConnection();
    }

    private static void check(int connection) {
        Path validated = null;
        progress = null;
        visibleProgress = true;
        noticeConnection = connection;
        try {
            var installed = installed();
            if (installed == null || !active(connection)) return;
            Asset asset = discover(installed, connection);
            if (asset == null) {
                return;
            }
            if (!active(connection)) return;
            Path config = FabricLoader.getInstance().getConfigDir();
            String notificationIdentity = asset.version().getFriendlyString() + ":" + asset.digest();
            boolean alreadyNotified = cn.oleda.find.resources.NotificationOnceStore.isClaimed(
                    config, "client-update-ready", notificationIdentity);
            visibleProgress = !alreadyNotified;
            String installedDigest = ReleaseInstaller.sha256(installed.path());
            requireActive(connection);
            Path preparation = Files.createDirectories(FabricLoader.getInstance().getGameDir().resolve("oleda-updates"));
            noticeUntil = 0;
            validated = prepareRelease(installed.path(), installed.id(), installed.environment(),
                    asset, preparation, connection, ClientReleaseUpdate::download);
            long validatedBytes = Files.size(validated);
            requireActive(connection);
            String replacementDigest = ReleaseInstaller.sha256(validated);
            requireActive(connection);
            queueReplacement(installed.path(), validated, installedDigest, replacementDigest);
            validated = null;
            staged = true;
            if (alreadyNotified || !cn.oleda.find.resources.NotificationOnceStore.claim(
                    config, "client-update-ready", notificationIdentity)) {
                visibleProgress = false;
                progress = null;
                noticeUntil = 0;
            } else {
                notice(ResourceDownloadCache.Stage.READY, "新版已下载，重启游戏生效",
                        validatedBytes, validatedBytes);
                noticeUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(14);
            }
        } catch (Exception e) {
            if (active(connection) && progress != null) {
                notice(ResourceDownloadCache.Stage.FAILED, "版本更新失败，稍后重试", 0, -1);
                noticeUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                cn.oleda.find.OverlayNotice.warning("Oleda 客户端更新失败", "已保留当前版本 · 稍后自动重试");
                System.out.println("[Oleda][update] " + e.getMessage());
            }
        } finally {
            if (validated != null) try { Files.deleteIfExists(validated); } catch (IOException ignored) {}
        }
    }

    @FunctionalInterface
    interface Downloader {
        void download(Asset asset, Path destination, int connection) throws IOException;
    }

    /** Prepare an exact outer JAR; neither a public manifest nor a patch digest grants a release key. */
    static Path prepareRelease(Path installed, String installedId, Map<String, Version> environment,
                               Asset full, Path preparation, int connection, Downloader downloader) throws Exception {
        requireActive(connection);
        String version = full.version().getFriendlyString();
        ReleaseDelta delta = full.encrypted() ? SecureSession.releaseDeltaFor(version, full.digest()) : null;
        if (delta != null && delta.matches(version, full.digest(), full.bytes())) {
            Path encryptedPatch = null;
            Path rawPatch = null;
            Path rebuilt = null;
            boolean complete = false;
            try {
                // The loader's installed path is the exact outer plaintext JAR, never an inner component.
                requireActive(connection);
                if (!Files.isRegularFile(installed, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(installed) != delta.baseBytes()
                        || !ReleaseInstaller.sha256(installed).equals(delta.baseSha256()))
                    throw new IOException("Installed release does not match delta base");
                requireActive(connection);
                encryptedPatch = Files.createTempFile(preparation, "oleda-patch-", ".oledadeltaenc");
                var sources = delta.sources().stream().map(source -> new Source(source.name(), source.url())).toList();
                Asset patch = new Asset(full.version(), delta.fileName(), sources, delta.patchBytes(), delta.patchSha256(), true);
                downloader.download(patch, encryptedPatch, connection);
                requireActive(connection);
                rawPatch = Files.createTempFile(preparation, "oleda-patch-", ".pending.delta");
                byte[] key = SecureSession.releaseKeyFor(version, full.digest());
                try {
                    requireActive(connection);
                    if (key == null) throw new IOException("Missing signed full-release key for delta");
                    notice(ResourceDownloadCache.Stage.VERIFYING, "验证增量更新包", patch.bytes(), patch.bytes());
                    OledaReleaseDeltaCipher.open(encryptedPatch, rawPatch, key, delta, () -> active(connection));
                } finally {
                    if (key != null) Arrays.fill(key, (byte) 0);
                }
                rebuilt = Files.createTempFile(preparation, "oleda-", ".pending.jar");
                BinaryDelta.apply(installed, rawPatch, rebuilt, delta.baseBytes(), delta.baseSha256(),
                        delta.targetBytes(), delta.targetSha256(), () -> active(connection),
                        bytes -> notice(ResourceDownloadCache.Stage.VERIFYING, "重建新版客户端", bytes, delta.targetBytes()));
                requireActive(connection);
                validate(rebuilt, installedId, full, environment);
                requireActive(connection);
                complete = true;
                return rebuilt;
            } catch (InterruptedIOException interrupted) {
                requireActive(connection);
                // A network timeout is retryable; an explicit cancellation is not.
                if (!(interrupted instanceof java.net.SocketTimeoutException)) throw interrupted;
            } catch (Exception failedDelta) {
                // Cancellation, disconnection and a new connection generation never trigger a full download.
                requireActive(connection);
            } finally {
                if (encryptedPatch != null) Files.deleteIfExists(encryptedPatch);
                if (rawPatch != null) Files.deleteIfExists(rawPatch);
                if (!complete && rebuilt != null) Files.deleteIfExists(rebuilt);
            }
        }

        requireActive(connection);
        Path downloaded = null;
        Path validated = null;
        boolean complete = false;
        try {
            downloaded = Files.createTempFile(preparation, "oleda-", full.encrypted() ? ".oledaenc" : ".pending.jar");
            // This is the one full attempt, including the downloader's existing source selection.
            downloader.download(full, downloaded, connection);
            requireActive(connection);
            if (full.encrypted()) {
                byte[] key = SecureSession.releaseKeyFor(version, full.digest());
                byte[] plain = null;
                try {
                    requireActive(connection);
                    if (key == null) throw new IOException("缺少与版本和密文绑定的发布密钥");
                    notice(ResourceDownloadCache.Stage.VERIFYING, "验证加密更新包", full.bytes(), full.bytes());
                    plain = decryptRelease(downloaded, full, key);
                    requireActive(connection);
                    validated = Files.createTempFile(preparation, "oleda-", ".pending.jar");
                    Files.write(validated, plain, StandardOpenOption.TRUNCATE_EXISTING);
                } finally {
                    if (key != null) Arrays.fill(key, (byte) 0);
                    if (plain != null) Arrays.fill(plain, (byte) 0);
                }
            } else {
                validated = downloaded;
            }
            requireActive(connection);
            long bytes = Files.size(validated);
            notice(ResourceDownloadCache.Stage.VERIFYING, "验证新版客户端", bytes, bytes);
            validate(validated, installedId, full, environment);
            requireActive(connection);
            complete = true;
            return validated;
        } finally {
            if (!complete && validated != null) Files.deleteIfExists(validated);
            if (downloaded != null && (!complete || !downloaded.equals(validated))) Files.deleteIfExists(downloaded);
        }
    }

    /**
     * Authenticate the public ciphertext and open it with the per-release key
     * delivered inside the signed server session. The caller owns the returned
     * plaintext array and must clear it after writing the staged JAR.
     */
    static byte[] decryptRelease(Path encryptedFile, Asset asset, byte[] releaseKey) throws Exception {
        if (!asset.encrypted()) throw new IOException("Release is not encrypted");
        if (releaseKey == null || releaseKey.length != 32) throw new IOException("Invalid release key");
        try {
            if (Files.size(encryptedFile) != asset.bytes()
                    || !ReleaseInstaller.sha256(encryptedFile).equals(asset.digest()))
                throw new IOException("Encrypted release SHA-256 mismatch");
            byte[] encrypted = Files.readAllBytes(encryptedFile);
            return OledaReleaseCipher.open(encrypted, releaseKey, asset.version().getFriendlyString());
        } finally {
            Arrays.fill(releaseKey, (byte) 0);
        }
    }

    private static Asset discover(Installed installed, int connection) throws IOException {
        return discoverFor(installed.id(), installed.version(), installed.environment().get("minecraft"), connection);
    }

    static Asset discoverFor(String id, Version current, Version minecraft, int connection) throws IOException {
        if (id == null || current == null || minecraft == null) return null;
        if (id.equals(PACK_ID)) {
            for (URI uri : serverManifestUris()) {
                requireActive(connection);
                String body = smallGet(uri, 512 * 1024);
                if (body == null) continue;
                Asset manifest;
                try {
                    manifest = selectManifest(body, Version.parse("0.0.0"), minecraft);
                } catch (Exception ignored) {
                    continue;
                }
                if (manifest != null)
                    return manifest.version().compareTo(current) > 0 ? manifest : null;
            }
        }

        requireActive(connection);
        HttpURLConnection request = request(FEED);
        request.setRequestProperty("Accept", "application/vnd.github+json");
        if (etag != null) request.setRequestProperty("If-None-Match", etag);
        try {
            int code = request.getResponseCode();
            if (code == 200) {
                etag = request.getHeaderField("ETag");
                try (var input = request.getInputStream()) {
                    byte[] body = input.readNBytes(2 * 1024 * 1024 + 1);
                    if (body.length > 2 * 1024 * 1024) throw new IOException("Oversized release feed");
                    Asset asset = select(new String(body, StandardCharsets.UTF_8), id, current, minecraft);
                    if (asset != null) return withGithubMirrors(asset);
                }
            }
        } catch (IOException ignored) {
            // Gitee and the dedicated server manifest remain independent fallback paths.
        } finally {
            request.disconnect();
        }

        if (!id.equals(PACK_ID)) return null;
        requireActive(connection);
        String gitee = smallGet(GITEE_FEED, 2 * 1024 * 1024);
        if (gitee == null) return null;
        for (URI uri : giteeManifestUris(gitee, current)) {
            requireActive(connection);
            String manifest = smallGet(uri, 512 * 1024);
            if (manifest == null) continue;
            Asset asset = selectManifest(manifest, current, minecraft);
            if (asset != null) return asset;
        }
        return null;
    }

    private static List<URI> serverManifestUris() {
        var uris = new ArrayList<URI>();
        try {
            String base = cn.oleda.find.OledaFind.config().fastArrivalApiUrl;
            if (base != null) {
                base = base.replaceAll("/+$", "");
                if (base.endsWith("/api")) base = base.substring(0, base.length() - 4);
                URI uri = URI.create(base + "/oleda-client-release.json");
                if (safeUri(uri) && "https".equalsIgnoreCase(uri.getScheme())) uris.add(uri);
            }
        } catch (RuntimeException ignored) {
            // The built-in official endpoint below remains available.
        }
        if (uris.stream().noneMatch(SERVER_MANIFEST::equals)) uris.add(SERVER_MANIFEST);
        return List.copyOf(uris);
    }

    private static Asset withGithubMirrors(Asset asset) {
        String prefix = "Oleda-Versionpack-" + asset.version().getFriendlyString();
        if (!(asset.name().equals(prefix + ".jar") || asset.name().equals(prefix + ".oledaenc"))) return asset;
        var sources = new ArrayList<Source>();
        sources.addAll(asset.sources());
        String base = "https://github.com/kelemiao/oleda/releases/download/versionpack-v"
                + asset.version().getFriendlyString() + "/" + asset.name();
        for (String name : List.of("gh-proxy.org", "gh-proxy.com", "ghproxy.net",
                "cdn.gh-proxy.org", "githubproxy.cc")) {
            sources.add(new Source(name, URI.create("https://" + name + "/" + base)));
        }
        return new Asset(asset.version(), asset.name(), List.copyOf(sources), asset.bytes(),
                asset.digest(), asset.encrypted());
    }

    private static String smallGet(URI uri, int maximum) throws IOException {
        HttpURLConnection connection = open(uri);
        try {
            int code = connection.getResponseCode();
            if (code != 200) return null;
            try (var input = connection.getInputStream()) {
                byte[] body = input.readNBytes(maximum + 1);
                if (body.length > maximum) throw new IOException("Oversized release metadata");
                return new String(body, StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }

    static Asset select(String feed, String id, Version current, Version minecraft) {
        Asset best = null;
        String prefix = id.equals(PACK_ID) ? "Oleda-Versionpack-" : "Oleda-" + minecraft.getFriendlyString() + "-";
        for (var entry : JsonParser.parseString(feed).getAsJsonArray()) {
            var release = entry.getAsJsonObject();
            if (release.get("draft").getAsBoolean() || release.get("prerelease").getAsBoolean()) continue;
            for (var item : release.getAsJsonArray("assets")) {
                try {
                    var object = item.getAsJsonObject();
                    String name = object.get("name").getAsString();
                    if (!name.startsWith(prefix) || !(name.endsWith(".jar") || name.endsWith(".oledaenc"))) continue;
                    boolean encrypted = name.endsWith(".oledaenc");
                    int suffix = encrypted ? ".oledaenc".length() : ".jar".length();
                    String number = name.substring(prefix.length(), name.length() - suffix);
                    if (!number.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) continue;
                    Version version = Version.parse(number);
                    if (version.compareTo(current) <= 0) continue;
                    URI uri = URI.create(object.get("browser_download_url").getAsString());
                    if (!trustedAsset(uri, name)) continue;
                    long bytes = object.get("size").getAsLong();
                    String digest = object.get("digest").getAsString();
                    if (bytes <= 0 || bytes > MAX_BYTES || !digest.matches("sha256:[a-f0-9]{64}")) continue;
                    if (best == null || version.compareTo(best.version()) > 0)
                        best = new Asset(version, name, List.of(new Source("GitHub", uri)), bytes,
                                digest.substring(7), encrypted);
                } catch (Exception ignored) {
                    // Older releases have no asset digest and cannot be installed automatically.
                }
            }
        }
        return best;
    }

    static Asset selectManifest(String body, Version current, Version minecraft) {
        if (current == null || minecraft == null) return null;
        try {
            var root = JsonParser.parseString(body).getAsJsonObject();
            int schema = root.get("schema").getAsInt();
            if ((schema != 1 && schema != 2)
                    || !PACK_ID.equals(root.get("id").getAsString())) return null;
            Version version = Version.parse(root.get("version").getAsString());
            if (version.compareTo(current) <= 0) return null;
            String name = root.get("file").getAsString();
            String base = "Oleda-Versionpack-" + version.getFriendlyString();
            boolean encrypted = schema == 2;
            boolean formatOk = encrypted
                    ? root.has("format") && "oledaenc-v1".equals(root.get("format").getAsString())
                        && name.equals(base + ".oledaenc")
                    : !root.has("format") && name.equals(base + ".jar");
            if (!formatOk) return null;
            long bytes = root.get("bytes").getAsLong();
            String digest = root.get("sha256").getAsString();
            if (bytes <= 0 || bytes > MAX_BYTES || !digest.matches("[a-f0-9]{64}")) return null;
            var array = root.getAsJsonArray("sources");
            if (array == null || array.isEmpty() || array.size() > 8) return null;
            var sources = new ArrayList<Source>();
            for (var element : array) {
                try {
                    var object = element.getAsJsonObject();
                    String sourceName = object.get("name").getAsString();
                    URI uri = URI.create(object.get("url").getAsString());
                    if (sourceName.isBlank() || sourceName.length() > 32
                            || sourceName.chars().anyMatch(Character::isISOControl)
                            || !trustedAsset(uri, name)
                            || sources.stream().anyMatch(source -> source.uri().equals(uri))) continue;
                    sources.add(new Source(sourceName, uri));
                } catch (Exception ignored) {
                    // One malformed mirror must not hide the other valid mirrors.
                }
            }
            return sources.isEmpty() ? null : new Asset(version, name, List.copyOf(sources), bytes,
                    digest, encrypted);
        } catch (Exception ignored) {
            return null;
        }
    }

    static List<URI> giteeManifestUris(String feed, Version current) {
        var candidates = new ArrayList<VersionedUri>();
        try {
            for (var entry : JsonParser.parseString(feed).getAsJsonArray()) {
                try {
                    var release = entry.getAsJsonObject();
                    if (release.has("prerelease") && release.get("prerelease").getAsBoolean()) continue;
                    String tag = release.get("tag_name").getAsString();
                    if (!tag.matches("versionpack-v[0-9]+\\.[0-9]+\\.[0-9]+")) continue;
                    Version version = Version.parse(tag.substring("versionpack-v".length()));
                    if (version.compareTo(current) <= 0) continue;
                    String jarName = "Oleda-Versionpack-" + version.getFriendlyString() + ".jar";
                    String encryptedName = "Oleda-Versionpack-" + version.getFriendlyString() + ".oledaenc";
                    String manifestName = "Oleda-Versionpack-" + version.getFriendlyString() + ".manifest.json";
                    URI manifest = null;
                    for (var assetElement : release.getAsJsonArray("assets")) {
                        try {
                            var asset = assetElement.getAsJsonObject();
                            String name = asset.get("name").getAsString();
                            if (!(name.equals(jarName) || name.equals(encryptedName) || name.equals(manifestName))) continue;
                            URI uri = URI.create(asset.get("browser_download_url").getAsString());
                            if (!giteeAsset(uri, name)) continue;
                            if (name.equals(manifestName)) manifest = uri;
                        } catch (Exception ignored) {
                            // Ignore malformed attachments and continue scanning the release.
                        }
                    }
                    if (manifest != null) candidates.add(new VersionedUri(version, manifest));
                } catch (Exception ignored) {
                    // Ignore unrelated or malformed Gitee releases.
                }
            }
        } catch (Exception ignored) {
            return List.of();
        }
        candidates.sort(Comparator.comparing(VersionedUri::version).reversed());
        return candidates.stream().map(VersionedUri::uri).distinct().limit(5).toList();
    }

    private record VersionedUri(Version version, URI uri) {}

    private static boolean trustedAsset(URI uri, String fileName) {
        if (!safeUri(uri) || !"https".equalsIgnoreCase(uri.getScheme())
                || !uri.getPath().endsWith("/" + fileName)) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath();
        String github = "/kelemiao/oleda/releases/download/";
        return switch (host) {
            case "edge.olela.online", "www.olela.online" ->
                    path.startsWith("/client-releases/");
            case "github.com" -> path.startsWith(github);
            case "gitee.com" -> path.startsWith("/kelemiao/oleda-resources/releases/download/");
            case "gh-proxy.org", "gh-proxy.com", "ghproxy.net",
                    "cdn.gh-proxy.org", "githubproxy.cc" ->
                    path.startsWith("/https://github.com" + github);
            default -> false;
        };
    }

    private static boolean giteeAsset(URI uri, String fileName) {
        return safeUri(uri) && "https".equalsIgnoreCase(uri.getScheme())
                && "gitee.com".equalsIgnoreCase(uri.getHost())
                && uri.getPath().startsWith("/kelemiao/oleda-resources/releases/download/")
                && uri.getPath().endsWith("/" + fileName);
    }

    private static boolean safeUri(URI uri) {
        return uri != null && uri.isAbsolute() && !uri.isOpaque() && uri.getHost() != null
                && !uri.getHost().isBlank() && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                && (uri.getPort() == -1 || uri.getPort() == 443)
                && uri.toASCIIString().length() <= 4096;
    }

    private static HttpURLConnection request(URI uri) throws IOException {
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(6_000);
        connection.setReadTimeout(8_000);
        connection.setRequestProperty("User-Agent", "Oleda-Client-Updater/2");
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Connection", "close");
        return connection;
    }

    private static HttpURLConnection open(URI uri) throws IOException {
        return open(uri, 0);
    }

    private static HttpURLConnection open(URI uri, int probeBytes) throws IOException {
        for (int redirects = 0; redirects <= 5; redirects++) {
            if (!safeUri(uri) || !"https".equalsIgnoreCase(uri.getScheme()))
                throw new IOException("Untrusted release URI");
            HttpURLConnection connection = request(uri);
            if (probeBytes > 0) connection.setRequestProperty("Range", "bytes=0-" + (probeBytes - 1));
            int code = connection.getResponseCode();
            if (code < 300 || code >= 400) return connection;
            String location = connection.getHeaderField("Location");
            connection.disconnect();
            if (location == null) throw new IOException("Missing release redirect");
            URI next = uri.resolve(location);
            if (!trustedRedirect(next)) throw new IOException("Untrusted release redirect");
            uri = next;
        }
        throw new IOException("Too many release redirects");
    }

    private static boolean trustedRedirect(URI uri) {
        if (!safeUri(uri) || !"https".equalsIgnoreCase(uri.getScheme())) return false;
        return switch (uri.getHost().toLowerCase(Locale.ROOT)) {
            case "api.github.com", "github.com", "release-assets.githubusercontent.com",
                    "objects.githubusercontent.com", "gitee.com", "foruda.gitee.com",
                    "edge.olela.online", "www.olela.online", "gh-proxy.org", "gh-proxy.com",
                    "ghproxy.net", "cdn.gh-proxy.org", "githubproxy.cc" -> true;
            default -> false;
        };
    }

    static void download(Asset asset, Path file, int connection) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
        var pool = Executors.newFixedThreadPool(asset.sources().size(), runnable -> {
            var thread = new Thread(runnable, "Oleda-release-probe");
            thread.setDaemon(true);
            return thread;
        });
        var completed = new ExecutorCompletionService<Source>(pool);
        var jobs = new ArrayList<Future<Source>>();
        Set<HttpURLConnection> connections = ConcurrentHashMap.newKeySet();
        IOException failure = new IOException("All release sources are unavailable");
        try {
            notice(ResourceDownloadCache.Stage.PROBING, "Oleda", "自动选择最佳下载源",
                    0, asset.bytes());
            for (Source source : asset.sources()) {
                jobs.add(completed.submit(() -> {
                    probe(source, asset.bytes(), connection, deadline, connections);
                    return source;
                }));
            }
            for (int i = 0; i < jobs.size(); i++) {
                Future<Source> candidate;
                do {
                    requireActive(connection);
                    try {
                        candidate = completed.poll(50, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Release source probe interrupted", error);
                    }
                } while (candidate == null && System.nanoTime() < deadline);
                if (candidate == null) break;
                Source source;
                try {
                    source = candidate.get();
                } catch (java.util.concurrent.ExecutionException ignored) {
                    continue;
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Release source probe interrupted", error);
                }
                try {
                    downloadSource(source, asset, file, connection, deadline, connections);
                    return;
                } catch (IOException error) {
                    failure = error;
                }
            }
            throw failure;
        } finally {
            for (Future<Source> job : jobs) job.cancel(true);
            pool.shutdownNow();
            for (HttpURLConnection open : connections) {
                var closer = new Thread(open::disconnect, "Oleda-release-cancel");
                closer.setDaemon(true);
                closer.start();
            }
        }
    }

    private static void probe(Source source, long bytes, int authorization, long deadline,
                              Set<HttpURLConnection> connections) throws IOException {
        int expected = (int) Math.min(64 * 1024, bytes);
        HttpURLConnection connection = open(source.uri(), expected);
        connections.add(connection);
        try {
            int code = connection.getResponseCode();
            if (code != 200 && code != 206) throw new IOException("Release probe HTTP " + code);
            String encoding = connection.getHeaderField("Content-Encoding");
            if (encoding != null && !encoding.equalsIgnoreCase("identity"))
                throw new IOException("Release probe content encoding");
            long length = connection.getContentLengthLong();
            if (code == 206) {
                String contentRange = connection.getHeaderField("Content-Range");
                if (contentRange == null || !contentRange.startsWith("bytes 0-" + (expected - 1) + "/" + bytes))
                    throw new IOException("Release probe range mismatch");
                if (length >= 0 && length != expected) throw new IOException("Release probe length mismatch");
            } else if (length >= 0 && length != bytes) {
                throw new IOException("Release probe length mismatch");
            }
            try (var input = connection.getInputStream()) {
                byte[] sample = new byte[expected];
                int read = 0;
                while (read < expected) {
                    requireActive(authorization);
                    if (System.nanoTime() >= deadline) throw new IOException("Release probe timed out");
                    int count = input.read(sample, read, expected - read);
                    if (count < 0) throw new IOException("Incomplete release probe");
                    read += count;
                }
            }
        } finally {
            connection.disconnect();
            connections.remove(connection);
        }
    }

    private static void downloadSource(Source source, Asset asset, Path file, int authorization,
                                       long deadline, Set<HttpURLConnection> connections) throws IOException {
        HttpURLConnection connection = request(source.uri());
        connections.add(connection);
        try {
            int code = connection.getResponseCode();
            if (code >= 300 && code < 400) {
                connection.disconnect();
                connections.remove(connection);
                connection = open(source.uri());
                connections.add(connection);
                code = connection.getResponseCode();
            }
            if (code != 200) throw new IOException("Release download HTTP " + code);
            String encoding = connection.getHeaderField("Content-Encoding");
            if (encoding != null && !encoding.equalsIgnoreCase("identity"))
                throw new IOException("Release download content encoding");
            long length = connection.getContentLengthLong();
            if (length >= 0 && length != asset.bytes()) throw new IOException("Release download length mismatch");
            notice(ResourceDownloadCache.Stage.DOWNLOADING, source.name(), "下载 " + asset.name(),
                    0, asset.bytes());
            long started = System.nanoTime();
            try (var input = connection.getInputStream();
                 var output = Files.newOutputStream(file, StandardOpenOption.TRUNCATE_EXISTING)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    requireActive(authorization);
                    if (System.nanoTime() >= deadline || (total += count) > asset.bytes())
                        throw new IOException("Release download exceeded its limits");
                    output.write(buffer, 0, count);
                    long rate = (long) (total * 1_000_000_000d / Math.max(1, System.nanoTime() - started));
                    progress = new ResourceDownloadCache.Progress(ResourceDownloadCache.Stage.DOWNLOADING,
                            source.name(), total, asset.bytes(), rate,
                            ResourceDownloadCache.Unit.BYTES, "下载 " + asset.name());
                }
                if (total != asset.bytes()) throw new IOException("Incomplete release download");
            }
        } finally {
            connection.disconnect();
            connections.remove(connection);
        }
    }

    private static void requireActive(int connection) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || !active(connection))
            throw new InterruptedIOException("Release authorization ended or update cancelled");
    }

    private static void notice(ResourceDownloadCache.Stage stage, String task, long done, long total) {
        notice(stage, "Oleda", task, done, total);
    }

    private static void notice(ResourceDownloadCache.Stage stage, String source, String task,
                               long done, long total) {
        progress = new ResourceDownloadCache.Progress(stage, source, done, total, 0,
                ResourceDownloadCache.Unit.BYTES, task);
    }

    static void validate(Path path, String installedId, Asset asset, Map<String, Version> environment) throws Exception {
        // Encrypted feeds carry the ciphertext size and digest in the asset.
        // decryptRelease() has already authenticated those bytes before this
        // method receives the temporary plaintext JAR.
        if (!asset.encrypted()
                && (Files.size(path) != asset.bytes()
                || !ReleaseInstaller.sha256(path).equals(asset.digest())))
            throw new IOException("Release SHA-256 mismatch");
        try (var zip = new ZipFile(path.toFile())) {
            JsonObject root = readMetadata(zip);
            if (!installedId.equals(root.get("id").getAsString())
                    || asset.version().compareTo(Version.parse(root.get("version").getAsString())) != 0)
                throw new IOException("Release identity mismatch");
            if (!compatible(root, environment)) throw new IOException("Incompatible release requirements");
            if (!PACK_ID.equals(installedId)) return;

            var nestedJars = root.getAsJsonArray("jars");
            if (nestedJars == null || nestedJars.size() > 8) throw new IOException("Invalid versionpack");
            for (var nested : nestedJars) {
                var jar = zip.getEntry(nested.getAsJsonObject().get("file").getAsString());
                if (jar == null || jar.getSize() <= 0 || jar.getSize() > MAX_BYTES)
                    throw new IOException("Invalid versionpack component");
                var copy = Files.createTempFile(path.getParent(), "oleda-component-", ".pending");
                try {
                    try (var input = zip.getInputStream(jar); var output = Files.newOutputStream(copy)) {
                        byte[] buffer = new byte[64 * 1024];
                        long total = 0;
                        int count;
                        while ((count = input.read(buffer)) != -1) {
                            if ((total += count) > jar.getSize()) throw new IOException("Oversized component");
                            output.write(buffer, 0, count);
                        }
                        if (total != jar.getSize()) throw new IOException("Incomplete component");
                    }
                    try (var inner = new ZipFile(copy.toFile())) {
                        JsonObject metadata = readMetadata(inner);
                        if ("oleda".equals(metadata.get("id").getAsString()) && compatible(metadata, environment))
                            return;
                    }
                } finally {
                    Files.deleteIfExists(copy);
                }
            }
            throw new IOException("No compatible Oleda component in release");
        }
    }

    private static JsonObject readMetadata(ZipFile zip) throws IOException {
        var entry = zip.getEntry("fabric.mod.json");
        if (entry == null) throw new IOException("Missing Fabric metadata");
        try (var input = zip.getInputStream(entry)) {
            return readMetadata(input);
        }
    }

    private static JsonObject readMetadata(java.io.InputStream input) throws IOException {
        byte[] data = input.readNBytes(128 * 1024 + 1);
        if (data.length > 128 * 1024) throw new IOException("Oversized Fabric metadata");
        return JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static boolean compatible(JsonObject metadata, Map<String, Version> environment) throws Exception {
        var depends = metadata.getAsJsonObject("depends");
        if (depends == null || !depends.has("minecraft")) return false;
        for (var dependency : depends.entrySet()) {
            var installed = environment.get(dependency.getKey());
            if (installed == null) return false;
            var constraint = dependency.getValue();
            if (constraint.isJsonPrimitive()) {
                if (!VersionPredicate.parse(constraint.getAsString()).test(installed)) return false;
            } else {
                boolean matched = false;
                for (var alternative : constraint.getAsJsonArray())
                    matched |= VersionPredicate.parse(alternative.getAsString()).test(installed);
                if (!matched) return false;
            }
        }
        return true;
    }

    private static void queueReplacement(Path installed, Path staged, String oldDigest, String digest) throws IOException {
        Path helper = Files.createTempDirectory(staged.getParent(), "installer-");
        Path classFile = helper.resolve("cn/oleda/find/resources/ReleaseInstaller.class");
        Files.createDirectories(classFile.getParent());
        try (var input = ReleaseInstaller.class.getResourceAsStream("ReleaseInstaller.class")) {
            if (input == null) throw new IOException("Missing release installer");
            Files.copy(input, classFile);
        }
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "javaw.exe" : "java");
        new ProcessBuilder(java.toString(), "-cp", helper.toString(), ReleaseInstaller.class.getName(),
                Long.toString(ProcessHandle.current().pid()), installed.toString(), staged.toString(),
                oldDigest, digest).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(staged.getParent().resolve("install.log").toFile())).start();
    }
}
