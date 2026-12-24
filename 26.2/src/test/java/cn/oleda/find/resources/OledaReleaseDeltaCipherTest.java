package cn.oleda.find.resources;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class OledaReleaseDeltaCipherTest {
    @TempDir Path temp;
    private static final String VERSION = "1.2.70";
    private static final String FULL_SHA = "a".repeat(64);
    private static final String BASE_SHA = "b".repeat(64);
    private static final String TARGET_SHA = "c".repeat(64);
    private static final byte[] RAW = "authenticated raw binary delta".repeat(8).getBytes(StandardCharsets.UTF_8);

    @Test void opensAuthenticatedPatchAndConsumesOnlyTheDisposableKeyCopy() throws Exception {
        var fixture = fixture(UnaryOperator.identity());
        byte[] key = key();
        Path raw = temp.resolve("raw.delta");
        open(fixture, raw, key, () -> true);
        assertArrayEquals(RAW, Files.readAllBytes(raw));
        assertArrayEquals(new byte[32], key);
    }

    @Test void rejectsEachMismatchedAuthenticatedContextBeforePublishingRawPatch() throws Exception {
        String[][] changes = {
                {"v=1|", "v=2|"},
                {"domain=oleda-release-delta-v1", "domain=oleda-release-v1"},
                {"release=1.2.70", "release=1.2.71"},
                {"codec=oleda-copy-add-v1", "codec=another-codec"},
                {"baseBytes=200", "baseBytes=201"},
                {"baseSha256=" + BASE_SHA, "baseSha256=" + "e".repeat(64)},
                {"targetBytes=3000", "targetBytes=3001"},
                {"targetSha256=" + TARGET_SHA, "targetSha256=" + "e".repeat(64)},
                {"fullCipherSha256=" + FULL_SHA, "fullCipherSha256=" + "e".repeat(64)},
                {"patchBytes=" + RAW.length, "patchBytes=" + (RAW.length + 1)},
                {"patchSha256=" + sha(RAW), "patchSha256=" + "e".repeat(64)},
                {"|baseBytes=200|baseSha256=" + BASE_SHA, "|baseSha256=" + BASE_SHA + "|baseBytes=200"},
                {"v=1|domain=", "v=01|domain="},
                {"|iv=", "|extra=value|iv="}
        };
        for (String[] change : changes) {
            var fixture = fixture(aad -> aad.replace(change[0], change[1]));
            assertRejected(fixture, "context-" + Arrays.hashCode(change));
        }
    }

    @Test void rejectsCipherHashMismatchAndAuthenticationFailureAndTruncation() throws Exception {
        var fixture = fixture(UnaryOperator.identity());
        byte[] tampered = Files.readAllBytes(fixture.encrypted());
        tampered[tampered.length - 1] ^= 1;
        Files.write(fixture.encrypted(), tampered);
        assertRejected(fixture, "cipher-hash");
        assertRejected(new Fixture(fixture.encrypted(), descriptor(tampered)), "gcm-tag");
        byte[] truncated = Arrays.copyOf(tampered, 100);
        Arrays.fill(truncated, 12, 16, (byte) 0);
        Files.write(fixture.encrypted(), truncated);
        assertRejected(new Fixture(fixture.encrypted(), descriptor(truncated)), "truncated");
    }

    @Test void cancellationDeletesTemporaryOutputAndClearsKeyWithoutFallback() throws Exception {
        var fixture = fixture(UnaryOperator.identity());
        Path raw = temp.resolve("cancelled.delta");
        byte[] key = key();
        var thrown = assertThrows(InvocationTargetException.class, () -> open(fixture, raw, key, () -> false));
        assertInstanceOf(InterruptedIOException.class, thrown.getCause());
        assertFalse(Files.exists(raw));
        assertArrayEquals(new byte[32], key);
    }

    @Test void refusesOutputAliasingTheEncryptedInput() throws Exception {
        var fixture = fixture(UnaryOperator.identity());
        byte[] before = Files.readAllBytes(fixture.encrypted());
        byte[] key = key();
        assertThrows(InvocationTargetException.class, () -> open(fixture, fixture.encrypted(), key, () -> true));
        assertArrayEquals(before, Files.readAllBytes(fixture.encrypted()));
        assertArrayEquals(new byte[32], key);
    }

    private Fixture fixture(UnaryOperator<String> change) throws Exception {
        byte[] encrypted = seal(RAW, key(), BASE_SHA, 200, TARGET_SHA, 3000, FULL_SHA, VERSION, change);
        Path file = Files.createTempFile(temp, "encrypted-", ".oledadeltaenc");
        Files.write(file, encrypted);
        return new Fixture(file, descriptor(encrypted));
    }

    private Object descriptor(byte[] encrypted) throws Exception {
        return ReleaseDeltaTest.descriptor("oleda-copy-add-v1", 200, BASE_SHA, 3000, TARGET_SHA,
                encrypted.length, sha(encrypted), FULL_SHA, VERSION,
                List.of(ReleaseDeltaTest.source("Oleda", ReleaseDeltaTest.url(VERSION))));
    }

    private void assertRejected(Fixture fixture, String name) throws Exception {
        Path raw = Files.createTempFile(temp, name, ".delta");
        byte[] key = key();
        var error = assertThrows(InvocationTargetException.class, () -> open(fixture, raw, key, () -> true), name);
        assertInstanceOf(IOException.class, error.getCause(), name);
        assertFalse(Files.exists(raw), name);
        assertArrayEquals(new byte[32], key, name);
    }

    private static void open(Fixture fixture, Path output, byte[] key, BooleanSupplier active) throws Exception {
        Class<?> cipher = ReleaseDeltaTest.requiredClass("OledaReleaseDeltaCipher");
        cipher.getMethod("open", Path.class, Path.class, byte[].class,
                        ReleaseDeltaTest.requiredClass("ReleaseDelta"), BooleanSupplier.class)
                .invoke(null, fixture.encrypted(), output, key, fixture.delta(), active);
    }

    static byte[] seal(byte[] raw, byte[] key, String baseSha, long baseBytes, String targetSha,
                       long targetBytes, String fullSha, String version, UnaryOperator<String> change) throws Exception {
        byte[] iv = new byte[12];
        Arrays.fill(iv, (byte) 31);
        String aadText = "v=1|domain=oleda-release-delta-v1|release=" + version
                + "|codec=oleda-copy-add-v1|baseBytes=" + baseBytes + "|baseSha256=" + baseSha
                + "|targetBytes=" + targetBytes + "|targetSha256=" + targetSha
                + "|fullCipherSha256=" + fullSha + "|patchBytes=" + raw.length + "|patchSha256=" + sha(raw)
                + "|iv=" + Base64.getUrlEncoder().withoutPadding().encodeToString(iv);
        byte[] aad = change.apply(aadText).getBytes(StandardCharsets.UTF_8);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad);
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.write("OLEDADLT".getBytes(StandardCharsets.US_ASCII));
            out.writeInt(1);
            out.writeInt(aad.length);
            out.write(aad);
            out.write(cipher.doFinal(raw));
        }
        return bytes.toByteArray();
    }

    static byte[] key() {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 17);
        return key;
    }

    static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private record Fixture(Path encrypted, Object delta) {}
}
