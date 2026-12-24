package cn.oleda.find.resources;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class BinaryDeltaTest {
    @TempDir Path temp;

    private static String sha(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static byte[] patch(byte[] base, byte[] target, int offset, int copied, byte[] added) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.write(new byte[]{'O','D','L','T','A','1',0,0});
            out.writeLong(base.length);
            out.writeLong(target.length);
            out.write(MessageDigest.getInstance("SHA-256").digest(base));
            out.write(MessageDigest.getInstance("SHA-256").digest(target));
            out.writeInt(2);
            out.writeByte(0);
            out.writeLong(offset);
            out.writeInt(copied);
            out.writeByte(1);
            out.writeInt(added.length);
            out.write(added);
        }
        return bytes.toByteArray();
    }

    private void apply(byte[] base, byte[] target, byte[] patch) throws Exception {
        Path source = temp.resolve("base"), delta = temp.resolve("patch"), output = temp.resolve("output");
        Files.write(source, base);
        Files.write(delta, patch);
        BinaryDelta.apply(source, delta, output, base.length, sha(base), target.length, sha(target), () -> true, ignored -> {});
    }

    @Test void copyAndAddReconstructExactTargetAndReportOutputBytes() throws Exception {
        byte[] base = "abcdefghijk".getBytes(), target = "cdefghNEW".getBytes();
        Path source = temp.resolve("base"), delta = temp.resolve("patch"), output = temp.resolve("output");
        Files.write(source, base);
        Files.write(delta, patch(base, target, 2, 6, "NEW".getBytes()));
        AtomicLong progress = new AtomicLong();
        BinaryDelta.apply(source, delta, output, base.length, sha(base), target.length, sha(target), () -> true, progress::set);
        assertArrayEquals(target, Files.readAllBytes(output));
        assertEquals(target.length, progress.get());
    }

    @Test void wrongBaseNeverPublishesOutput() throws Exception {
        byte[] base = "abcdefghijk".getBytes(), target = "cdefghNEW".getBytes();
        byte[] patch = patch(base, target, 2, 6, "NEW".getBytes());
        base[0] ^= 1;
        assertThrows(IOException.class, () -> apply(base, target, patch));
        assertFalse(Files.exists(temp.resolve("output")));
    }

    @Test void truncatedTrailingCorruptedAndOutOfRangeOperationsFailAndCleanOutput() throws Exception {
        byte[] base = "abcdefghijk".getBytes(), target = "cdefghNEW".getBytes();
        byte[] valid = patch(base, target, 2, 6, "NEW".getBytes());
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        byte[] corrupt = valid.clone(); corrupt[corrupt.length - 1] ^= 1;
        for (byte[] broken : new byte[][]{Arrays.copyOf(valid, valid.length - 1), trailing, corrupt,
                patch(base, target, 8, 6, "NEW".getBytes()), patch(base, target, -1, 6, "NEW".getBytes())}) {
            assertThrows(IOException.class, () -> apply(base, target, broken));
            assertFalse(Files.exists(temp.resolve("output")));
        }
    }

    @Test void cancellationIsDistinctAndDoesNotDamageInputs() throws Exception {
        byte[] base = "abcdefghijk".getBytes(), target = "cdefghNEW".getBytes();
        Path source = temp.resolve("base"), delta = temp.resolve("patch"), output = temp.resolve("output");
        byte[] patch = patch(base, target, 2, 6, "NEW".getBytes());
        Files.write(source, base); Files.write(delta, patch);
        assertThrows(InterruptedIOException.class, () -> BinaryDelta.apply(source, delta, output,
                base.length, sha(base), target.length, sha(target), () -> false, ignored -> {}));
        assertFalse(Files.exists(output));
        assertArrayEquals(base, Files.readAllBytes(source));
        assertArrayEquals(patch, Files.readAllBytes(delta));
    }

    @Test void outputCannotAliasEitherInput() throws Exception {
        byte[] base = "abcdefghijk".getBytes(), target = "cdefghNEW".getBytes();
        Path source = temp.resolve("base"), delta = temp.resolve("patch");
        Files.write(source, base); Files.write(delta, patch(base, target, 2, 6, "NEW".getBytes()));
        assertThrows(IOException.class, () -> BinaryDelta.apply(source, delta, source,
                base.length, sha(base), target.length, sha(target), () -> true, ignored -> {}));
        assertArrayEquals(base, Files.readAllBytes(source));
    }
}
