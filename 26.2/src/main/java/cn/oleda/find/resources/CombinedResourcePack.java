package cn.oleda.find.resources;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import java.util.function.BooleanSupplier;

/** OLR1 carries point and structure streams; OLR2 adds downloadable fonts and large UI art. */
public record CombinedResourcePack(byte[] pictures, byte[] structure, byte[] uiAssets) {
    static final int HEADER_BYTES = 12;
    static final int MIN_BYTES = HEADER_BYTES + 2 * 33;
    private static final int MAGIC_V1 = 0x4F4C5231;
    private static final int MAGIC_V2 = 0x4F4C5232;

    public static CombinedResourcePack read(Path file, long bytes, String sha256, String pictureSha,
                                            String structureSha, BooleanSupplier active) throws IOException {
        return read(file,bytes,sha256,pictureSha,structureSha,active,n->{});
    }

    public static CombinedResourcePack read(Path file, long bytes, String sha256, String pictureSha,
                                            String structureSha, BooleanSupplier active,
                                            java.util.function.LongConsumer progress) throws IOException {
        return read(file, bytes, sha256, pictureSha, structureSha, null, active, progress);
    }

    public static CombinedResourcePack read(Path file, long bytes, String sha256, String pictureSha,
                                            String structureSha, String uiAssetsSha, BooleanSupplier active) throws IOException {
        return read(file, bytes, sha256, pictureSha, structureSha, uiAssetsSha, active, n -> {});
    }

    public static CombinedResourcePack read(Path file, long bytes, String sha256, String pictureSha,
                                            String structureSha, String uiAssetsSha, BooleanSupplier active,
                                            java.util.function.LongConsumer progress) throws IOException {
        var verified = verify(file, bytes, sha256, pictureSha, structureSha, uiAssetsSha, active, progress);
        if (!verified.matches(bytes, sha256, pictureSha, structureSha))
            throw new IOException("Resource component digest mismatch");
        if (!verified.matchesUi(uiAssetsSha))
            throw new IOException("Resource UI component digest mismatch");
        return verified.pack;
    }

    /** A private in-memory snapshot of the exact ciphertext hashed at startup. */
    public static final class Verified {
        private final CombinedResourcePack pack;
        private final long bytes;
        private final String sha256, pictureSha, structureSha, uiAssetsSha;
        private final boolean trusted;

        private Verified(CombinedResourcePack pack, long bytes, String sha256, String pictureSha,
                         String structureSha, String uiAssetsSha, boolean trusted) {
            this.pack = pack;
            this.bytes = bytes;
            this.sha256 = sha256;
            this.pictureSha = pictureSha;
            this.structureSha = structureSha;
            this.uiAssetsSha = uiAssetsSha;
            this.trusted = trusted;
        }

        public boolean matches(long bytes, String sha256, String pictureSha, String structureSha) {
            if (this.bytes != bytes || !matches(sha256)) return false;
            // A trusted snapshot (integrity check off) carries no component digests.
            if (trusted) return true;
            return this.pictureSha.equals(pictureSha) && this.structureSha.equals(structureSha);
        }

        public boolean matches(String sha256) { return this.sha256.equals(sha256); }

        public boolean matchesUi(String sha256) {
            if (trusted) return true;
            return sha256 == null ? uiAssetsSha == null : sha256.equals(uiAssetsSha);
        }

        /** Read without digests (setting launchIntegrityCheck off); see {@link CombinedResourcePack#trust}. */
        public boolean trusted() { return trusted; }

        public CombinedResourcePack authorizedPack(long bytes, String sha256, String pictureSha, String structureSha) {
            return matches(bytes, sha256, pictureSha, structureSha) ? pack : null;
        }

        public CombinedResourcePack authorizedPack(long bytes, String sha256, String pictureSha,
                                                   String structureSha, String uiAssetsSha) {
            return matches(bytes, sha256, pictureSha, structureSha) && matchesUi(uiAssetsSha) ? pack : null;
        }
    }

    public static Verified verify(Path file, long bytes, String sha256, BooleanSupplier active,
                                  java.util.function.LongConsumer progress) throws IOException {
        return verify(file, bytes, sha256, null, null, null, active, progress);
    }

    public static Verified verify(Path file, long bytes, String sha256, String pictureSha,
                                  String structureSha, String uiAssetsSha, BooleanSupplier active,
                                  java.util.function.LongConsumer progress) throws IOException {
        return load(file, bytes, sha256, pictureSha, structureSha, uiAssetsSha, active, progress, true);
    }

    /**
     * Same length and layout checks and the same in-memory snapshot as {@link #verify}, without
     * reading digests. Used when the player turned the per-launch integrity check off: the file
     * is trusted by name and length, and the signed manifest still decides which version is
     * wanted. A trusted snapshot authorizes by length and whole-file digest only.
     */
    public static Verified trust(Path file, long bytes, String sha256, BooleanSupplier active) throws IOException {
        return load(file, bytes, sha256, null, null, null, active, n -> {}, false);
    }

    private static Verified load(Path file, long bytes, String sha256, String pictureSha,
                                 String structureSha, String uiAssetsSha, BooleanSupplier active,
                                 java.util.function.LongConsumer progress, boolean digests) throws IOException {
        if (bytes < MIN_BYTES || bytes > ResourceDownloadCache.MAX_BYTES || Files.size(file) != bytes)
            throw new IOException("Combined resource length mismatch");
        MessageDigest whole = digests ? digest() : null, picturesHash = digests ? digest() : null,
                structureHash = digests ? digest() : null, uiHash = digests ? digest() : null;
        try (var input = new DataInputStream(digests
                ? new DigestInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), whole)
                : Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
            int magic = input.readInt();
            if (magic != MAGIC_V1 && magic != MAGIC_V2) throw new IOException("Unknown resource pack format");
            int pictures = input.readInt(), structure = input.readInt();
            int ui = magic == MAGIC_V2 ? input.readInt() : 0;
            long header = magic == MAGIC_V2 ? HEADER_BYTES + Integer.BYTES : HEADER_BYTES;
            if (pictures < 33 || structure < 33 || ui < 0
                    || header + (long) pictures + structure + ui != bytes)
                throw new IOException("Invalid resource pack layout");
            byte[] images = component(input, pictures, picturesHash, active, n -> progress.accept(HEADER_BYTES + n));
            byte[] index = component(input, structure, structureHash, active, n -> progress.accept(HEADER_BYTES + pictures + n));
            byte[] assets = magic == MAGIC_V2
                    ? component(input, ui, uiHash, active,
                            n -> progress.accept(header + pictures + structure + n))
                    : null;
            if (input.read() != -1 || digests && !sha256.equals(HexFormat.of().formatHex(whole.digest())))
                throw new IOException("Combined resource digest mismatch");
            check(active);
            String pictureDigest = digests ? HexFormat.of().formatHex(picturesHash.digest()) : pictureSha;
            String structureDigest = digests ? HexFormat.of().formatHex(structureHash.digest()) : structureSha;
            String uiDigest = assets == null ? null : digests ? HexFormat.of().formatHex(uiHash.digest()) : uiAssetsSha;
            if (digests && (pictureSha != null && !pictureSha.equals(pictureDigest)
                    || structureSha != null && !structureSha.equals(structureDigest)
                    || uiAssetsSha != null && !uiAssetsSha.equals(uiDigest)))
                throw new IOException("Resource component digest mismatch");
            return new Verified(new CombinedResourcePack(images, index, assets), bytes, sha256,
                    pictureDigest, structureDigest, uiDigest, !digests);
        }
    }

    /** Publish the exact verified bytes, even if the original file in the import folder is replaced. */
    public void cache(Path directory, String sha256, BooleanSupplier active) throws IOException {
        Files.createDirectories(directory);
        Path partial = Files.createTempFile(directory, sha256 + "-", ".part");
        try {
            MessageDigest hash = digest();
            try (var out = new DataOutputStream(new DigestOutputStream(new BufferedOutputStream(Files.newOutputStream(partial)), hash))) {
                out.writeInt(uiAssets == null ? MAGIC_V1 : MAGIC_V2);
                out.writeInt(pictures.length);
                out.writeInt(structure.length);
                if (uiAssets != null) out.writeInt(uiAssets.length);
                out.write(pictures);
                out.write(structure);
                if (uiAssets != null) out.write(uiAssets);
            }
            if (!sha256.equals(HexFormat.of().formatHex(hash.digest()))) throw new IOException("Combined resource digest mismatch");
            check(active);
            Files.move(partial, directory.resolve(sha256 + ".oledapack"),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private static byte[] component(DataInputStream input, int length, MessageDigest hash, BooleanSupplier active,
                                    java.util.function.LongConsumer progress) throws IOException {
        check(active);
        byte[] data = new byte[length];
        for (int position = 0; position < length;) {
            check(active);
            int count = Math.min(128 * 1024, length - position);
            input.readFully(data, position, count);
            if (hash != null) hash.update(data, position, count);
            position += count;
            progress.accept(position);
        }
        return data;
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static void check(BooleanSupplier active) throws IOException {
        if (Thread.currentThread().isInterrupted() || !active.getAsBoolean())
            throw new InterruptedIOException("Resource operation cancelled");
    }
}
