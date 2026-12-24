package cn.oleda.find.localflight;

import cn.oleda.find.CloudUiAssets;
import cn.oleda.find.TestPackages;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WallpaperCloudSourceTest {
    @TempDir Path temp;

    @AfterEach void cleanup() {
        CloudUiAssets.resetForTests();
    }

    @Test void downloadedWallpaperIsPreferredOverTheBundledThumbnail() throws Exception {
        CloudUiAssets.useRootForTests(temp.resolve("cache"));
        var plain = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(plain)) {
            for (String name : required()) {
                zip.putNextEntry(new ZipEntry("assets/oleda/" + name));
                zip.write(name.equals("wallpapers/default_1123.png")
                        ? "cloud-wallpaper".getBytes(StandardCharsets.UTF_8)
                        : new byte[]{1});
                zip.closeEntry();
            }
        }
        byte[] encrypted = encrypt(plain.toByteArray());
        String sha = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(encrypted));
        assertTrue(CloudUiAssets.install(encrypted, TestPackages.KEY, sha, () -> true, ignored -> {}));
        Path selected = WallpaperService.cloudWallpaperPath();
        assertNotNull(selected);
        assertArrayEquals("cloud-wallpaper".getBytes(StandardCharsets.UTF_8),
                java.nio.file.Files.readAllBytes(selected));
    }

    @Test void cloudWallpaperLeavesOutTheSameNamedBundledThumbnail() {
        Path user = temp.resolve("me.png");
        Path cloud = temp.resolve("cache/default_1123.png");
        Path bundled = temp.resolve("builtin/default_1123.png");
        Path other = temp.resolve("builtin/other.png");
        assertEquals(List.of(user, cloud, other), WallpaperService.compose(List.of(user), cloud, List.of(bundled, other), null));
        // No cloud copy: the bundled thumbnails are all that is left, so they stay.
        assertEquals(List.of(user, bundled, other), WallpaperService.compose(List.of(user), null, List.of(bundled, other), null));
    }

    @Test void avoidingTheLastPictureNeverEmptiesThePoolAndComparesPaths() {
        Path cloud = temp.resolve("cache/default_1123.png");
        Path bundled = temp.resolve("builtin/default_1123.png");
        Path other = temp.resolve("builtin/other.png");
        Path a = temp.resolve("a.png");
        Path b = temp.resolve("b.png");
        // More than one candidate: the previous one is left out.
        assertEquals(List.of(other), WallpaperService.compose(List.of(), cloud, List.of(other), cloud));
        // Only one candidate left: it repeats rather than falling back to the 256x256 picture.
        assertEquals(List.of(cloud), WallpaperService.compose(List.of(), cloud, List.of(), cloud));
        assertEquals(List.of(b), WallpaperService.compose(List.of(a, b), null, List.of(), a));
        // A file with the same name in another folder is a different picture and stays.
        assertEquals(List.of(a, b), WallpaperService.compose(List.of(a, b), null, List.of(), temp.resolve("elsewhere/a.png")));
        // duplicatesNeverEmptyThePool: only one occurrence goes, the other stays.
        assertEquals(List.of(a, b), WallpaperService.compose(List.of(a, a, b), null, List.of(), a));
        assertEquals(List.of(a), WallpaperService.compose(List.of(a, a), null, List.of(), a));
    }

    private static String[] required() {
        return new String[]{
                "font/phigros_title_cjk.ttf",
                "font/phigros_title.ttf",
                "font/modernui/inter-frozen-medium.otf",
                "font/modernui/muii18ncompat.ttf",
                "font/modernui/source-han-sans-cn-medium.otf",
                "font/white_space/selawik_light.ttf",
                "font/white_space/selawik_semilight.ttf",
                "wallpapers/default_1123.png",
                "textures/gui/structure_side.png"};
    }

    private static byte[] encrypt(byte[] plain) throws Exception {
        byte[] nonce = new byte[12];
        new java.security.SecureRandom().nextBytes(nonce);
        var cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,
                new javax.crypto.spec.SecretKeySpec(TestPackages.KEY, "AES"),
                new javax.crypto.spec.GCMParameterSpec(128, nonce));
        var output = new ByteArrayOutputStream();
        output.write(new byte[]{'X', 'F', 'G', '1', 1});
        output.write(nonce);
        output.write(cipher.doFinal(plain));
        return output.toByteArray();
    }
}
