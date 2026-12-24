package cn.oleda.find.resources;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class OledaReleaseCipherTest {
    @Test
    void encryptedReleaseRoundTripsAndBindsTheReleaseIdentity() throws Exception {
        Class<?> codec = codecClass();
        Method seal = codec.getDeclaredMethod("seal", byte[].class, byte[].class, String.class);
        Method open = codec.getDeclaredMethod("open", byte[].class, byte[].class, String.class);
        seal.setAccessible(true);
        open.setAccessible(true);

        byte[] key = filled(32, 7);
        byte[] payload = "Oleda encrypted release payload".getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = (byte[]) seal.invoke(null, payload, key, "1.2.68");

        assertFalse(new String(encrypted, 0, 2, StandardCharsets.ISO_8859_1).equals("PK"),
                "release bytes on public mirrors must not be a readable JAR");
        assertArrayEquals(payload, (byte[]) open.invoke(null, encrypted, key, "1.2.68"));
        assertThrows(InvocationTargetException.class,
                () -> open.invoke(null, encrypted, key, "1.2.69"));
    }

    @Test
    void wrongKeyAndTamperedCiphertextAreRejected() throws Exception {
        Class<?> codec = codecClass();
        Method seal = codec.getDeclaredMethod("seal", byte[].class, byte[].class, String.class);
        Method open = codec.getDeclaredMethod("open", byte[].class, byte[].class, String.class);
        seal.setAccessible(true);
        open.setAccessible(true);
        byte[] key = filled(32, 3);
        byte[] encrypted = (byte[]) seal.invoke(null,
                filled(4096, 11), key, "1.2.68");

        assertThrows(InvocationTargetException.class,
                () -> open.invoke(null, encrypted, filled(32, 4), "1.2.68"));
        byte[] damaged = encrypted.clone();
        damaged[damaged.length - 1] ^= 1;
        assertThrows(InvocationTargetException.class,
                () -> open.invoke(null, damaged, key, "1.2.68"));
    }

    @Test
    void pythonPublishedEnvelopeIsReadableByTheClient() throws Exception {
        Class<?> codec = codecClass();
        Method open = codec.getDeclaredMethod("open", byte[].class, byte[].class, String.class);
        open.setAccessible(true);
        String fixture = """
                T0xFREFFTkMAAAABAAAAgXY9MXxyZWxlYXNlPTEuMi42OHxwbGFpbkJ5dGVzPTIyfHBsYWluU2hhMjU2PWNkMjI0NzhhMDg4MjQwODJiNzFiYmJiN2EyNTVmNjNhODA1NGI4Njk5Yzc5NzU2ZjRmY2VkMGViMjM3ZjFiODl8aXY9UVpnbURybFF1WmwtcWN4WK7SR/e/IZCLDUSSWUoiseRjXlrcn7DGMaPfL+N9fvT7Yt2sIfGl
                """.replaceAll("\\s+", "");
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) key[i] = (byte) i;

        byte[] plain = (byte[]) open.invoke(null, Base64.getDecoder().decode(fixture), key, "1.2.68");
        assertArrayEquals("cross-language-release".getBytes(StandardCharsets.UTF_8), plain);
    }

    private static Class<?> codecClass() {
        try {
            return Class.forName("cn.oleda.find.resources.OledaReleaseCipher");
        } catch (ClassNotFoundException missing) {
            assertNotNull(null, "encrypted release codec is required");
            throw new AssertionError(missing);
        }
    }

    private static byte[] filled(int length, int value) {
        byte[] bytes = new byte[length];
        java.util.Arrays.fill(bytes, (byte) value);
        return bytes;
    }
}
