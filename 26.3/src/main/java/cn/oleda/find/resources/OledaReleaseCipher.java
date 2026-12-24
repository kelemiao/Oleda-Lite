package cn.oleda.find.resources;

import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Authenticated public-release envelope. The public bytes contain only a
 * bounded header and AES-256-GCM ciphertext; the content key is delivered by
 * the authenticated session.
 */
public final class OledaReleaseCipher {
    static final byte[] MAGIC = "OLEDAENC".getBytes(StandardCharsets.US_ASCII);
    static final int FORMAT_VERSION = 1;
    private static final int MAX_HEADER = 16 * 1024;
    private static final int MAX_PLAIN = 128 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private OledaReleaseCipher() {
    }

    public static byte[] seal(byte[] plain, byte[] key, String releaseVersion) {
        try {
            requireKey(key);
            if (plain == null || plain.length == 0 || plain.length > MAX_PLAIN)
                throw new IllegalArgumentException("invalid release payload");
            requireVersion(releaseVersion);
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            JsonObject header = new JsonObject();
            header.addProperty("v", FORMAT_VERSION);
            header.addProperty("release", releaseVersion);
            header.addProperty("plainBytes", plain.length);
            header.addProperty("plainSha256", sha256(plain));
            header.addProperty("iv", B64.encodeToString(iv));
            byte[] aad = canonicalHeader(header);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, 0, 32, "AES"),
                    new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad);
            byte[] ciphertext = cipher.doFinal(plain);

            ByteArrayOutputStream bytes = new ByteArrayOutputStream(aad.length + ciphertext.length + 40);
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                output.write(MAGIC);
                output.writeInt(FORMAT_VERSION);
                output.writeInt(aad.length);
                output.write(aad);
                output.write(ciphertext);
            }
            return bytes.toByteArray();
        } catch (Exception failure) {
            throw new IllegalArgumentException("release_encrypt_failed", failure);
        }
    }

    public static byte[] open(byte[] encrypted, byte[] key, String expectedRelease) {
        try {
            requireKey(key);
            requireVersion(expectedRelease);
            if (encrypted == null || encrypted.length < MAGIC.length + 12)
                throw new IllegalArgumentException("release payload is truncated");
            ByteBuffer input = ByteBuffer.wrap(encrypted);
            byte[] magic = new byte[MAGIC.length];
            input.get(magic);
            if (!MessageDigest.isEqual(MAGIC, magic))
                throw new IllegalArgumentException("bad release magic");
            if (input.getInt() != FORMAT_VERSION)
                throw new IllegalArgumentException("unsupported release envelope");
            int headerLength = input.getInt();
            if (headerLength <= 0 || headerLength > MAX_HEADER || headerLength > input.remaining())
                throw new IllegalArgumentException("invalid release header length");
            byte[] aad = new byte[headerLength];
            input.get(aad);
            String[] fields = new String(aad, StandardCharsets.UTF_8).split("\\|", -1);
            if (fields.length != 5
                    || !fields[0].equals("v=" + FORMAT_VERSION)
                    || !fields[1].equals("release=" + expectedRelease)
                    || !fields[2].startsWith("plainBytes=")
                    || !fields[3].startsWith("plainSha256=")
                    || !fields[4].startsWith("iv="))
                throw new IllegalArgumentException("release identity mismatch");
            int plainBytes = Integer.parseInt(fields[2].substring("plainBytes=".length()));
            if (plainBytes <= 0 || plainBytes > MAX_PLAIN)
                throw new IllegalArgumentException("invalid release payload length");
            byte[] iv = B64D.decode(fields[4].substring("iv=".length()));
            if (iv.length != 12) throw new IllegalArgumentException("invalid release IV");
            byte[] ciphertext = new byte[input.remaining()];
            input.get(ciphertext);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, 0, 32, "AES"),
                    new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad);
            byte[] plain = cipher.doFinal(ciphertext);
            if (plain.length != plainBytes
                    || !MessageDigest.isEqual(sha256Bytes(plain),
                    HexFormat.of().parseHex(fields[3].substring("plainSha256=".length()))))
                throw new IllegalArgumentException("release plaintext digest mismatch");
            return plain;
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalArgumentException("release_decrypt_failed", failure);
        }
    }

    static String extension() {
        return ".oledaenc";
    }

    private static byte[] canonicalHeader(JsonObject header) {
        // Fixed field order is the AAD; the parser verifies the exact bytes that
        // were authenticated rather than reserialising after decryption.
        return ("v=" + header.get("v").getAsInt()
                + "|release=" + header.get("release").getAsString()
                + "|plainBytes=" + header.get("plainBytes").getAsLong()
                + "|plainSha256=" + header.get("plainSha256").getAsString()
                + "|iv=" + header.get("iv").getAsString())
                .getBytes(StandardCharsets.UTF_8);
    }

    private static void requireKey(byte[] key) {
        if (key == null || key.length != 32) throw new IllegalArgumentException("release key must be 32 bytes");
    }

    private static void requireVersion(String releaseVersion) {
        if (releaseVersion == null
                || !releaseVersion.matches("[0-9]+\\.[0-9]+\\.[0-9]+"))
            throw new IllegalArgumentException("invalid release version");
    }

    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(sha256Bytes(data));
    }

    private static byte[] sha256Bytes(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(data);
    }
}
