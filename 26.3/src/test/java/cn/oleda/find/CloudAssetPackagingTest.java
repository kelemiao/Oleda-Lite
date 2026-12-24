package cn.oleda.find;

import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CloudAssetPackagingTest {
    @Test void only256PixelContentArtRemainsInsideTheMod() throws Exception {
        ClassLoader resources = getClass().getClassLoader();
        for (String font : new String[]{
                "assets/oleda/font/phigros_title_cjk.ttf",
                "assets/oleda/font/phigros_title.ttf",
                "assets/oleda/font/modernui/inter-frozen-medium.otf",
                "assets/oleda/font/modernui/muii18ncompat.ttf",
                "assets/oleda/font/white_space/selawik_light.ttf",
                "assets/oleda/font/white_space/selawik_semilight.ttf"}) {
            assertNull(resources.getResource(font), font);
        }
        assertImageSize(resources, "assets/oleda/icon.png", 256, 256);
        assertImageSize(resources, "assets/oleda/wallpapers/default_1123.png", 256, 256);
        assertImageSize(resources, "assets/oleda/textures/gui/structure_side.png", 256, 256);
    }

    @Test void fullResolutionSourceAssetsRemainAvailableForCloudPublication() {
        Path root = Path.of("cloud-assets", "assets", "oleda");
        for (String file : new String[]{
                // Lite：不带字体；只留转场壁纸和结构图。
                "wallpapers/default_1123.png",
                "textures/gui/structure_side.png"}) {
            assertTrue(Files.isRegularFile(root.resolve(file)), file);
        }
    }

    private static void assertImageSize(ClassLoader resources, String name, int width, int height)
            throws Exception {
        try (InputStream input = resources.getResourceAsStream(name)) {
            assertNotNull(input, name);
            BufferedImage image = ImageIO.read(input);
            assertNotNull(image, name);
            assertEquals(width, image.getWidth(), name);
            assertEquals(height, image.getHeight(), name);
        }
    }
}
