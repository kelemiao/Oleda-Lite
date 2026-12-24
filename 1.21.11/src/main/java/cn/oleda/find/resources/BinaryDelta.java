package cn.oleda.find.resources;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/** Reconstructs exact release bytes; authorization belongs to the signed manifest. */
public final class BinaryDelta {
    public static final String CODEC = "oleda-copy-add-v1";
    public static final long MAX_BYTES = 256L * 1024 * 1024;
    private static final long MAX_PATCH_BYTES = MAX_BYTES + 8L * 1024 * 1024;
    private static final int MAX_OPERATIONS = 262_144;
    private static final byte[] MAGIC = {'O', 'D', 'L', 'T', 'A', '1', 0, 0};

    private BinaryDelta() {}

    public static void apply(Path base, Path patch, Path output,
            long baseBytes, String baseSha256, long targetBytes, String targetSha256,
            BooleanSupplier active, LongConsumer progress) throws IOException {
        Path source = base.toAbsolutePath().normalize();
        Path delta = patch.toAbsolutePath().normalize();
        Path destination = output.toAbsolutePath().normalize();
        if (destination.equals(source) || destination.equals(delta)
                || Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
                    && (Files.isSameFile(destination, source) || Files.isSameFile(destination, delta))) {
            throw new IOException("Delta output aliases an input");
        }
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(delta, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(destination)
                || Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
                    && (!Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS) || Files.size(destination) != 0)) {
            throw new IOException("Delta inputs or temporary output are not ordinary files");
        }
        boolean complete = false;
        try {
            requireActive(active);
            if (baseBytes < 1 || baseBytes > MAX_BYTES || targetBytes < 1 || targetBytes > MAX_BYTES
                    || !digestText(baseSha256) || !digestText(targetSha256)
                    || Files.size(source) != baseBytes || Files.size(delta) < 92
                    || Files.size(delta) > MAX_PATCH_BYTES
                    || !hash(source, active).equals(baseSha256)) {
                throw new IOException("Delta base identity or limits differ");
            }
            MessageDigest digest = digest();
            try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(delta)));
                 var original = FileChannel.open(source, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
                 var result = new BufferedOutputStream(Files.newOutputStream(destination,
                         StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                         StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))) {
                if (!Arrays.equals(input.readNBytes(8), MAGIC)
                        || input.readLong() != baseBytes || input.readLong() != targetBytes
                        || !HexFormat.of().formatHex(input.readNBytes(32)).equals(baseSha256)
                        || !HexFormat.of().formatHex(input.readNBytes(32)).equals(targetSha256)) {
                    throw new IOException("Delta header identity differs");
                }
                int operations = input.readInt();
                if (operations < 1 || operations > MAX_OPERATIONS) throw new IOException("Delta operation limit");
                byte[] buffer = new byte[64 * 1024];
                long written = 0;
                for (int operation = 0; operation < operations; operation++) {
                    requireActive(active);
                    int kind = input.readUnsignedByte();
                    long offset = kind == 0 ? input.readLong() : 0;
                    if (kind != 0 && kind != 1) throw new IOException("Unknown delta operation");
                    int length = input.readInt();
                    if (length < 1 || length > targetBytes - written
                            || kind == 0 && (offset < 0 || offset > baseBytes - length)) {
                        throw new IOException("Delta operation exceeds input or output boundaries");
                    }
                    long remaining = length;
                    while (remaining > 0) {
                        requireActive(active);
                        int count = (int) Math.min(buffer.length, remaining);
                        if (kind == 0) {
                            ByteBuffer view = ByteBuffer.wrap(buffer, 0, count);
                            int copied = 0;
                            while (view.hasRemaining()) {
                                requireActive(active);
                                int received = original.read(view, offset + copied);
                                if (received < 1) throw new EOFException("Delta base truncated");
                                copied += received;
                            }
                            offset += count;
                        } else {
                            input.readFully(buffer, 0, count);
                        }
                        result.write(buffer, 0, count);
                        digest.update(buffer, 0, count);
                        remaining -= count;
                        written += count;
                        progress.accept(written);
                    }
                }
                requireActive(active);
                if (written != targetBytes || input.read() != -1
                        || !HexFormat.of().formatHex(digest.digest()).equals(targetSha256)) {
                    throw new IOException("Delta reconstructed target length or SHA differs");
                }
            }
            requireActive(active);
            complete = true;
        } finally {
            if (!complete) Files.deleteIfExists(destination);
        }
    }

    private static boolean digestText(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static String hash(Path file, BooleanSupplier active) throws IOException {
        MessageDigest digest = digest();
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                requireActive(active);
                digest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void requireActive(BooleanSupplier active) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || !active.getAsBoolean()) {
            throw new InterruptedIOException("Delta reconstruction cancelled");
        }
    }
}
