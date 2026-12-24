package cn.oleda.find.resources;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** Immutable metadata; only the verified session claim may authorize its use. */
public record ReleaseDelta(String codec, String baseSha256, long baseBytes,
                           String targetSha256, long targetBytes,
                           String patchSha256, long patchBytes, List<Source> sources,
                           String fullCipherSha256, String targetVersion) {
    public static final String CODEC = "oleda-copy-add-v1";
    public static final long MAX_BYTES = 128L * 1024 * 1024;

    public record Source(String name, URI url) {
        public Source {
            if (name == null || name.isBlank() || name.length() > 64
                    || name.chars().anyMatch(Character::isISOControl) || url == null)
                throw new IllegalArgumentException("Invalid release delta source");
        }
    }

    public ReleaseDelta {
        if (!CODEC.equals(codec) || !digest(baseSha256) || !digest(targetSha256)
                || !digest(patchSha256) || !digest(fullCipherSha256)
                || !bounded(baseBytes) || !bounded(targetBytes) || !bounded(patchBytes)
                || patchBytes < 97 || patchBytes >= targetBytes || baseSha256.equals(targetSha256)
                || targetVersion == null || !targetVersion.matches("[0-9]+\\.[0-9]+\\.[0-9]+"))
            throw new IllegalArgumentException("Invalid release delta identity or limits");
        if (sources == null || sources.isEmpty() || sources.size() > 8)
            throw new IllegalArgumentException("Invalid release delta source count");
        sources = List.copyOf(sources);
        var urls = new HashSet<URI>();
        String name = fileName(targetVersion);
        for (Source source : sources) {
            if (!trustedAsset(source.url(), name) || !urls.add(source.url()))
                throw new IllegalArgumentException("Untrusted or duplicate release delta source");
        }
    }

    public boolean matches(String version, String fullCipherDigest, long fullCipherBytes) {
        return targetVersion.equals(version) && fullCipherSha256.equalsIgnoreCase(fullCipherDigest)
                && bounded(fullCipherBytes) && patchBytes < fullCipherBytes;
    }

    public String fileName() {
        return fileName(targetVersion);
    }

    public static String fileName(String version) {
        return "Oleda-Versionpack-" + version + ".oledadeltaenc";
    }

    static boolean trustedAsset(URI uri, String fileName) {
        if (uri == null || !uri.isAbsolute() || uri.isOpaque() || uri.getHost() == null
                || uri.getHost().isBlank() || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || uri.getRawQuery() != null
                || (uri.getPort() != -1 && uri.getPort() != 443) || uri.toASCIIString().length() > 4096
                || !"https".equalsIgnoreCase(uri.getScheme())
                || uri.getPath() == null || !uri.getPath().endsWith("/" + fileName)) return false;
        String path = uri.getPath();
        String github = "/kelemiao/oleda/releases/download/";
        return switch (uri.getHost().toLowerCase(Locale.ROOT)) {
            case "edge.olela.online", "www.olela.online" -> path.startsWith("/client-releases/");
            case "github.com" -> path.startsWith(github);
            case "gitee.com" -> path.startsWith("/kelemiao/oleda-resources/releases/download/");
            case "gh-proxy.org", "gh-proxy.com", "ghproxy.net", "cdn.gh-proxy.org", "githubproxy.cc" ->
                    path.startsWith("/https://github.com" + github);
            default -> false;
        };
    }

    private static boolean digest(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static boolean bounded(long value) {
        return value > 0 && value <= MAX_BYTES;
    }
}
