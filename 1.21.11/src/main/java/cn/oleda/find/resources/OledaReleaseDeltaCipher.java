package cn.oleda.find.resources;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.function.BooleanSupplier;

/** Opens the domain-separated encrypted COPY/ADD envelope using a disposable release-key copy. */
public final class OledaReleaseDeltaCipher {
    private static final byte[] MAGIC = "OLEDADLT".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_HEADER = 16 * 1024;

    private OledaReleaseDeltaCipher() {}

    /** Consumes and clears key on every path. Failed or cancelled temporary output is deleted. */
    public static void open(Path encryptedPatch, Path rawPatch, byte[] key,
                            ReleaseDelta delta, BooleanSupplier active) throws IOException {
        boolean ownsOutput = false;
        boolean complete = false;
        try {
            if (key == null || key.length != 32 || delta == null)
                throw new IOException("Invalid release delta key or descriptor");
            Path source = encryptedPatch.toAbsolutePath().normalize();
            Path destination = rawPatch.toAbsolutePath().normalize();
            if (source.equals(destination) || Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
                    && Files.isSameFile(source, destination))
                throw new IOException("Release delta output aliases ciphertext");
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(destination)
                    || Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
                    && (!Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS) || Files.size(destination) != 0))
                throw new IOException("Release delta requires ordinary temporary files");
            ownsOutput = true;
            requireActive(active);
            if (Files.size(source) != delta.patchBytes() || delta.patchBytes() < 32)
                throw new IOException("Encrypted release delta length mismatch");
            MessageDigest encryptedHash = digest();
            try (var input = new DataInputStream(new BufferedInputStream(new DigestInputStream(
                    Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS), encryptedHash)))) {
                if (!Arrays.equals(input.readNBytes(MAGIC.length), MAGIC) || input.readInt() != 1)
                    throw new IOException("Unsupported release delta envelope");
                int headerBytes = input.readInt();
                if (headerBytes < 1 || headerBytes > MAX_HEADER || headerBytes > delta.patchBytes() - 32)
                    throw new IOException("Invalid release delta AAD length");
                byte[] aad = input.readNBytes(headerBytes);
                if (aad.length != headerBytes) throw new IOException("Truncated release delta AAD");
                String[] fields = new String(aad, StandardCharsets.UTF_8).split("\\|", -1);
                if (fields.length != 12 || !fields[9].matches("patchBytes=[1-9][0-9]*")
                        || !fields[10].matches("patchSha256=[a-f0-9]{64}")
                        || !fields[11].matches("iv=[A-Za-z0-9_-]{16}"))
                    throw new IOException("Invalid release delta AAD");
                long rawBytes;
                try { rawBytes = Long.parseLong(fields[9].substring("patchBytes=".length())); }
                catch (NumberFormatException invalid) { throw new IOException("Invalid raw delta length", invalid); }
                if (rawBytes < 92 || rawBytes > ReleaseDelta.MAX_BYTES
                        || delta.patchBytes() != 16L + headerBytes + rawBytes + 16)
                    throw new IOException("Raw release delta length mismatch");
                String expected = "v=1|domain=oleda-release-delta-v1|release=" + delta.targetVersion()
                        + "|codec=" + delta.codec() + "|baseBytes=" + delta.baseBytes()
                        + "|baseSha256=" + delta.baseSha256() + "|targetBytes=" + delta.targetBytes()
                        + "|targetSha256=" + delta.targetSha256()
                        + "|fullCipherSha256=" + delta.fullCipherSha256()
                        + "|" + fields[9] + "|" + fields[10] + "|" + fields[11];
                if (!MessageDigest.isEqual(aad, expected.getBytes(StandardCharsets.UTF_8)))
                    throw new IOException("Release delta authorization mismatch");
                byte[] iv = Base64.getUrlDecoder().decode(fields[11].substring(3));
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
                cipher.updateAAD(aad);
                MessageDigest rawHash = digest();
                long written = 0;
                try (var output = Files.newOutputStream(destination, StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    long encryptedBytes = 16L + headerBytes;
                    while ((count = input.read(buffer)) != -1) {
                        requireActive(active);
                        encryptedBytes += count;
                        if (encryptedBytes > delta.patchBytes())
                            throw new IOException("Oversized encrypted release delta");
                        byte[] plain = cipher.update(buffer, 0, count);
                        if (plain != null) {
                            try {
                                if ((written += plain.length) > rawBytes) throw new IOException("Oversized raw delta");
                                rawHash.update(plain);
                                output.write(plain);
                            } finally { Arrays.fill(plain, (byte) 0); }
                        }
                    }
                    requireActive(active);
                    if (encryptedBytes != delta.patchBytes()
                            || !HexFormat.of().formatHex(encryptedHash.digest()).equals(delta.patchSha256()))
                        throw new IOException("Encrypted release delta SHA-256 mismatch");
                    byte[] tail = cipher.doFinal();
                    try {
                        if ((written += tail.length) != rawBytes) throw new IOException("Raw delta length mismatch");
                        rawHash.update(tail);
                        if (!HexFormat.of().formatHex(rawHash.digest()).equals(fields[10].substring("patchSha256=".length())))
                            throw new IOException("Raw release delta SHA-256 mismatch");
                        requireActive(active);
                        output.write(tail);
                    } finally { Arrays.fill(tail, (byte) 0); }
                }
            }
            requireActive(active);
            complete = true;
        } catch (IOException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IOException("Release delta authentication failed", failure);
        } finally {
            if (key != null) Arrays.fill(key, (byte) 0);
            if (ownsOutput && !complete) Files.deleteIfExists(rawPatch);
        }
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static void requireActive(BooleanSupplier active) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || !active.getAsBoolean())
            throw new InterruptedIOException("Release delta decryption cancelled");
    }
}
