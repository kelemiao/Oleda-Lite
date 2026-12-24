package cn.oleda.find.resources;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CombinedResourcePackTest {
    @TempDir Path temp;

    private static String sha(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    @Test void verifiesBothComponentsAndRejectsSignedButInconsistentLayout() throws Exception {
        byte[] pictures = new byte[48], structure = new byte[36];
        pictures[12] = 1;
        structure[24] = 2;
        var out = new ByteArrayOutputStream();
        try (var data = new DataOutputStream(out)) {
            data.writeBytes("OLR1");
            data.writeInt(pictures.length);
            data.writeInt(structure.length);
            data.write(pictures);
            data.write(structure);
        }
        byte[] packed = out.toByteArray();
        Path file = Files.write(temp.resolve("release.oledapack"), packed);
        var clean = CombinedResourcePack.read(file, packed.length, sha(packed), sha(pictures), sha(structure), () -> true);
        assertArrayEquals(pictures, clean.pictures());
        assertArrayEquals(structure, clean.structure());
        assertThrows(IOException.class, () -> CombinedResourcePack.read(file, packed.length, sha(packed), sha(pictures), sha(structure), () -> false));
        assertThrows(IOException.class, () -> CombinedResourcePack.read(file, packed.length, sha(packed), sha(structure), sha(pictures), () -> true));
        packed[packed.length - 1] ^= 1;
        Files.write(file, packed);
        assertThrows(IOException.class, () -> CombinedResourcePack.read(file, packed.length, sha(packed), sha(pictures), sha(structure), () -> true));
        packed[11] += 1;
        Files.write(file, packed);
        assertThrows(IOException.class, () -> CombinedResourcePack.read(file, packed.length, sha(packed), sha(pictures), sha(structure), () -> true));
    }

    @Test void trustSkipsDigestsButKeepsTheLengthAndLayoutChecks() throws Exception {
        byte[] pictures = new byte[48], structure = new byte[36];
        pictures[12] = 1;
        structure[24] = 2;
        var out = new ByteArrayOutputStream();
        try (var data = new DataOutputStream(out)) {
            data.writeBytes("OLR1");
            data.writeInt(pictures.length);
            data.writeInt(structure.length);
            data.write(pictures);
            data.write(structure);
        }
        byte[] packed = out.toByteArray();
        String whole = sha(packed);
        Path file = Files.write(temp.resolve("trusted.oledapack"), packed);
        var trusted = CombinedResourcePack.trust(file, packed.length, whole, () -> true);
        CombinedResourcePack trustedPack = trusted.authorizedPack(packed.length, whole, null, null, null);
        assertArrayEquals(pictures, trustedPack.pictures());
        assertArrayEquals(structure, trustedPack.structure());
        assertTrue(trusted.trusted());
        // Authorized by length and whole-file digest only: the component digests were not read.
        assertNotNull(trusted.authorizedPack(packed.length, whole, "unread-picture-digest", "unread-structure-digest", null));
        assertNull(trusted.authorizedPack(packed.length + 1, whole, null, null, null));
        assertNull(trusted.authorizedPack(packed.length, "0".repeat(64), null, null, null));
        // Length, layout and cancellation are still checked.
        assertThrows(IOException.class, () -> CombinedResourcePack.trust(file, packed.length + 1, whole, () -> true));
        assertThrows(IOException.class, () -> CombinedResourcePack.trust(file, packed.length, whole, () -> false));
        // The bytes themselves are not: a flipped byte still loads (that is the trade-off of the
        // setting), while the verifying read rejects the same file.
        packed[packed.length - 1] ^= 1;
        Files.write(file, packed);
        var stillTrusted = CombinedResourcePack.trust(file, packed.length, whole, () -> true);
        assertEquals((byte) 1,
                stillTrusted.authorizedPack(packed.length, whole, null, null, null).structure()[structure.length - 1]);
        assertThrows(IOException.class, () -> CombinedResourcePack.verify(file, packed.length, whole, () -> true, n -> {}));
        // A verified snapshot is not trusted: it still requires the component digests.
        packed[packed.length - 1] ^= 1;
        Files.write(file, packed);
        var verified = CombinedResourcePack.verify(file, packed.length, whole, () -> true, n -> {});
        assertFalse(verified.trusted());
        assertNull(verified.authorizedPack(packed.length, whole, "unread-picture-digest", "unread-structure-digest", null));
        assertNotNull(verified.authorizedPack(packed.length, whole, sha(pictures), sha(structure), null));
    }

    @Test void verifiesCloudUiComponentInOlr2Pack() throws Exception {
        byte[] pictures = new byte[48], structure = new byte[36], ui = new byte[40];
        pictures[12] = 1;
        structure[24] = 2;
        ui[30] = 3;
        var out = new ByteArrayOutputStream();
        try (var data = new DataOutputStream(out)) {
            data.writeBytes("OLR2");
            data.writeInt(pictures.length);
            data.writeInt(structure.length);
            data.writeInt(ui.length);
            data.write(pictures);
            data.write(structure);
            data.write(ui);
        }
        byte[] packed = out.toByteArray();
        Path file = Files.write(temp.resolve("release-v2.oledapack"), packed);
        var clean = CombinedResourcePack.read(file, packed.length, sha(packed), sha(pictures),
                sha(structure), sha(ui), () -> true);
        assertArrayEquals(pictures, clean.pictures());
        assertArrayEquals(structure, clean.structure());
        assertArrayEquals(ui, clean.uiAssets());
        assertThrows(IOException.class, () -> CombinedResourcePack.read(file, packed.length,
                sha(packed), sha(pictures), sha(structure), "0".repeat(64), () -> true));
        packed[packed.length - 1] ^= 1;
        Files.write(file, packed);
        assertThrows(IOException.class, () -> CombinedResourcePack.read(file, packed.length,
                sha(packed), sha(pictures), sha(structure), sha(ui), () -> true));
    }
}
