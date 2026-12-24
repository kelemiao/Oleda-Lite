package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.file.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LosslessImageCacheTest {
    @Test void decodesLongBackReferencesAcrossTransparentBorders() throws Exception {
        byte[] source;
        try(var in=getClass().getResourceAsStream("/image-cache/transparent-border.webp")){source=in.readAllBytes();}
        var png=LosslessImageCache.png(source,directory,TestPackages.KEY);
        try(var in=getClass().getResourceAsStream("/image-cache/transparent-border.png")){
            var expected=ImageIO.read(in);var actual=ImageIO.read(new ByteArrayInputStream(png));
            assertEquals(expected.getWidth(),actual.getWidth());assertEquals(expected.getHeight(),actual.getHeight());
            assertArrayEquals(expected.getRGB(0,0,expected.getWidth(),expected.getHeight(),null,0,expected.getWidth()),
                    actual.getRGB(0,0,actual.getWidth(),actual.getHeight(),null,0,actual.getWidth()));
        }
    }
    @TempDir Path directory;
    private byte[] fixture(String extension) throws IOException {
        try (var in = getClass().getResourceAsStream("/image-cache/exact." + extension)) {
            return in.readAllBytes();
        }
    }
    private void samePixels(byte[] actual) throws IOException {
        var expected = ImageIO.read(new ByteArrayInputStream(fixture("png")));
        var decoded = ImageIO.read(new ByteArrayInputStream(actual));
        assertEquals(expected.getWidth(), decoded.getWidth());
        assertEquals(expected.getHeight(), decoded.getHeight());
        assertArrayEquals(expected.getRGB(0,0,12,10,null,0,12), decoded.getRGB(0,0,12,10,null,0,12));
    }
    @Test void preservesEveryRgbaPixelAndReusesTheExtractedCache() throws Exception {
        byte[] first = LosslessImageCache.png(fixture("webp"), directory, TestPackages.KEY);
        samePixels(first);
        Path cache;
        try (var files = Files.list(directory)) { cache = files.findFirst().orElseThrow(); }
        byte[] encrypted = Files.readAllBytes(cache);
        assertFalse(java.util.Arrays.equals(first, encrypted), "decrypted images must not persist on disk");
        var sentinel = java.nio.file.attribute.FileTime.fromMillis(1234000);
        Files.setLastModifiedTime(cache, sentinel);
        assertArrayEquals(first, LosslessImageCache.png(fixture("webp"), directory, TestPackages.KEY));
        assertEquals(sentinel, Files.getLastModifiedTime(cache), "cache hit must not decode/rewrite the image");
    }
    @Test void rebuildsCorruptedOrWrongKeyCachesWithoutChangingPixels() throws Exception {
        byte[] first = LosslessImageCache.png(fixture("webp"), directory, TestPackages.KEY);
        Path cache;
        try (var files = Files.list(directory)) { cache = files.findFirst().orElseThrow(); }
        Files.write(cache, new byte[]{1,2,3});
        samePixels(LosslessImageCache.png(fixture("webp"), directory, TestPackages.KEY));
        byte[] other = TestPackages.KEY.clone(); other[0] ^= 1;
        samePixels(LosslessImageCache.png(fixture("webp"), directory, other));
        assertArrayEquals(first, LosslessImageCache.png(fixture("webp"), directory, TestPackages.KEY));
    }
    @Test void handlesUnwritableCacheAndRejectsMalformedImages() throws Exception {
        Path file = directory.resolve("not-a-directory"); Files.writeString(file,"occupied");
        samePixels(LosslessImageCache.png(fixture("webp"), file, TestPackages.KEY));
        assertThrows(IOException.class, () -> LosslessImageCache.png(new byte[]{1,2,3},directory,TestPackages.KEY));
    }
}
