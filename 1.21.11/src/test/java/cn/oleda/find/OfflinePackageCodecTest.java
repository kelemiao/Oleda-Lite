package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;

class OfflinePackageCodecTest {

	private static final String EMPTY_WORLDGEN = """
			{"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},"structures":[],"biomes":{}}
			""";

    @Test
    void archiveResourceRemainsReadableAfterTheArchiveHasClosed() throws Exception {
        Path encrypted = TestPackages.xfg(EMPTY_WORLDGEN);
        Path jar = Files.createTempFile("oleda-shared-assets", ".jar");
        try (var output = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new java.util.zip.ZipEntry("assets/oleda/worldgen.xfg"));
            output.write(Files.readAllBytes(encrypted));
            output.closeEntry();
        }
        try (var resource = OfflinePackageCodec.openArchiveResource(jar, "/assets/oleda/worldgen.xfg")) {
            org.junit.jupiter.api.Assertions.assertArrayEquals(Files.readAllBytes(encrypted), resource.readAllBytes());
        }
        try (var resource = OfflinePackageCodec.openArchiveResource(jar, "/assets/oleda/worldgen.xfg");
             var decoded = OfflinePackageCodec.openStream(resource, TestPackages.KEY)) {
            assertDoesNotThrow(() -> WorldgenData.load(decoded));
        }
        org.junit.jupiter.api.Assertions.assertNull(OfflinePackageCodec.openArchiveResource(jar, "/assets/oleda/absent"));
    }

	@Test
	void loadsAnAuthenticatedXfgPackage() throws Exception {
		Path file = TestPackages.xfg(EMPTY_WORLDGEN);

		assertDoesNotThrow(() -> WorldgenData.load(file, TestPackages.KEY));
	}

	@Test
	void rejectsAOneByteTamper() throws Exception {
		Path file = TestPackages.xfg(EMPTY_WORLDGEN);
		byte[] bytes = Files.readAllBytes(file);
		bytes[bytes.length - 1] ^= 1;
		Files.write(file, bytes);

		assertThrows(IOException.class, () -> WorldgenData.load(file, TestPackages.KEY));
	}

	@Test
	void rejectsTheLegacyPlaintextGzipFile() throws Exception {
		Path file = TestPackages.plaintextGzip(EMPTY_WORLDGEN);

		assertThrows(IOException.class, () -> WorldgenData.load(file, TestPackages.KEY));
	}

	@Test
	void persistsTheOfflinePackageLoadSwitch() throws Exception {
		Path gameDirectory = Files.createTempDirectory("oleda-config");
		FindConfig config = new FindConfig(gameDirectory);
		config.loadOfflinePackage = false;
		config.save();

		FindConfig loaded = new FindConfig(gameDirectory);
		loaded.load();

		assertFalse(loaded.loadOfflinePackage);
	}

	@Test
	void createsTheOfflinePackageDirectoryForTheSettingsScreen() throws Exception {
		FindConfig config = new FindConfig(Files.createTempDirectory("oleda-config-folder"));

		config.ensureDataDirectory();

		assertFalse(Files.notExists(config.dataDirectory()));
	}

	@Test
	void loadsTheReleasePackageWhenItsPathIsProvided() throws Exception {
		String releasePackage = System.getProperty("xaeroFind.releasePackage");
		Assumptions.assumeTrue(releasePackage != null && !releasePackage.isBlank());

		assertDoesNotThrow(() -> WorldgenData.load(Path.of(releasePackage), TestPackages.dataKeyOrSkip()));
	}
}
