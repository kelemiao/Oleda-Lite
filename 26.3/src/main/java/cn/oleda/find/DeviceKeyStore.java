package cn.oleda.find;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Per-install secret used to wrap the server-issued, long-lived client key.
 *
 * <p>This deliberately does not derive the wrapping key from the public player
 * UUID. A copied {@code settings.json} alone therefore cannot reveal the
 * server key. Losing the device secret fails closed and forces re-enrollment.
 */
final class DeviceKeyStore {
    private static final String SECRET_FILE = "device.key";
    private static final String VERSION_PREFIX = "v2:";
    private static final byte[] AAD =
            "oleda-device-wrap-v2".getBytes(StandardCharsets.UTF_8);
    private static final int SECRET_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private DeviceKeyStore() {
    }

    static byte[] loadOrCreate(Path stateDir) throws Exception {
        Files.createDirectories(stateDir);
        Path file = stateDir.resolve(SECRET_FILE).toAbsolutePath().normalize();
        if (Files.isRegularFile(file)) {
            return readSecret(file);
        }

        byte[] generated = new byte[SECRET_BYTES];
        RANDOM.nextBytes(generated);
        try {
            Files.write(file, generated, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            restrictPermissions(file);
            return generated;
        } catch (java.nio.file.FileAlreadyExistsException race) {
            return readSecret(file);
        }
    }

    static String seal(String plaintext, byte[] secret) throws Exception {
        requireSecret(secret);
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secret, "AES"),
                new GCMParameterSpec(128, iv));
        cipher.updateAAD(AAD);
        byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[iv.length + ciphertext.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ciphertext, 0, out, iv.length, ciphertext.length);
        return VERSION_PREFIX + Base64.getEncoder().encodeToString(out);
    }

    static String open(String blob, byte[] secret) throws Exception {
        requireSecret(secret);
        if (blob == null || !blob.startsWith(VERSION_PREFIX)) {
            throw new IllegalArgumentException("unsupported device-key envelope");
        }
        byte[] raw = Base64.getDecoder().decode(blob.substring(VERSION_PREFIX.length()));
        if (raw.length < 12 + 16) {
            throw new IllegalArgumentException("device-key envelope too short");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(secret, "AES"),
                new GCMParameterSpec(128, raw, 0, 12));
        cipher.updateAAD(AAD);
        return new String(cipher.doFinal(raw, 12, raw.length - 12), StandardCharsets.UTF_8);
    }

    static String openExisting(Path stateDir, String blob) throws Exception {
        Path file = stateDir.resolve(SECRET_FILE).toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException("device key missing");
        }
        return open(blob, readSecret(file));
    }

    private static byte[] readSecret(Path file) throws Exception {
        byte[] secret = Files.readAllBytes(file);
        requireSecret(secret);
        return secret;
    }

    private static void requireSecret(byte[] secret) {
        if (secret == null || secret.length != SECRET_BYTES) {
            throw new IllegalArgumentException("device key must be 32 bytes");
        }
    }

    private static void restrictPermissions(Path file) {
        try {
            Set<PosixFilePermission> perms = EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(file, perms);
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            // Windows has no POSIX mode; the file remains under the game config directory.
        }
    }
}
