package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

class DeviceKeyStoreTest {
    @Test
    void installSecretIsRandomStableAndProtectsTheStoredKey() throws Exception {
        Path first = Files.createTempDirectory("oleda-device-a");
        Path second = Files.createTempDirectory("oleda-device-b");

        byte[] secretA = DeviceKeyStore.loadOrCreate(first);
        byte[] secretA2 = DeviceKeyStore.loadOrCreate(first);
        byte[] secretB = DeviceKeyStore.loadOrCreate(second);

        assertArrayEquals(secretA, secretA2);
        assertEquals(32, secretA.length);
        assertTrue(!java.util.Arrays.equals(secretA, secretB));

        String blob = DeviceKeyStore.seal("long-lived-server-key", secretA);
        assertEquals("long-lived-server-key", DeviceKeyStore.open(blob, secretA));
        assertThrows(Exception.class, () -> DeviceKeyStore.open(blob, secretB));
    }

    @Test
    void existingEncryptedKeyIsRejectedWhenInstallSecretIsMissing() throws Exception {
        Path source = Files.createTempDirectory("oleda-device-source");
        Path target = Files.createTempDirectory("oleda-device-target");
        byte[] secret = DeviceKeyStore.loadOrCreate(source);
        String blob = DeviceKeyStore.seal("secret", secret);

        assertThrows(Exception.class, () -> DeviceKeyStore.openExisting(target, blob));
    }
}
