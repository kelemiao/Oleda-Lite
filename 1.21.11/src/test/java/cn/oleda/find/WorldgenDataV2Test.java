package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

class WorldgenDataV2Test {

	@Test
	void rejectsTheUnauditedSchemaOneFormat() throws Exception {
		Path file = gzip("{\"format\":\"xaero-find-worldgen\",\"schemaVersion\":1,\"structures\":[],\"biomes\":{}}");

		assertThrows(IOException.class, () -> WorldgenData.load(file, TestPackages.KEY));
	}

	@Test
	void rejectsSchemaTwoWhenTheCoverageManifestReportsFailures() throws Exception {
		Path file = gzip("{\"format\":\"xaero-find-worldgen\",\"schemaVersion\":2,\"coverage\":{\"failed\":[{\"id\":\"x\"}]},\"structures\":[],\"biomes\":{}}");

		assertThrows(IOException.class, () -> WorldgenData.load(file, TestPackages.KEY));
	}

	@Test
	void findsTheNearestMatchingBiomeFromTheOfflineGrid() throws Exception {
		Path file = gzip("""
				{"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},"structures":[],"biomes":{"inner":{"bounds":{"minX":0,"minZ":0,"maxX":128,"maxZ":0},"step":64,"ids":["minecraft:plains","minecraft:desert"],"rows":[[0,1,1,1,0,1]]}}}
				""");

		WorldgenData.BiomeRec hit = WorldgenData.load(file, TestPackages.KEY).nearestBiome("minecraft:plains", 100, 0, false);
		assertEquals(new WorldgenData.BiomeRec("minecraft:plains", 128, 0), hit);
	}

	@Test
	void preservesUnknownPl3xMapCellsWithoutShiftingKnownNetherBiomes() throws Exception {
		Path file = gzip("""
				{"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},"structures":[],"biomes":{"nether":{"bounds":{"minX":0,"minZ":0,"maxX":128,"maxZ":0},"step":64,"ids":["minecraft:nether_wastes","minecraft:warped_forest"],"rows":[[0,1,-1,1,1,1]]}}}
				""");

		WorldgenData data = WorldgenData.load(file, TestPackages.KEY);
		assertEquals("minecraft:nether_wastes", data.netherBiomeAt(0, 0));
		assertNull(data.netherBiomeAt(64, 0));
		assertEquals("minecraft:warped_forest", data.netherBiomeAt(128, 0));
	}

	@Test
	void findsTheNearestBiomeFromAWholeCategoryInOneResult() throws Exception {
		Path file = gzip("""
				{"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},"structures":[],"biomes":{"inner":{"bounds":{"minX":0,"minZ":0,"maxX":128,"maxZ":0},"step":64,"ids":["minecraft:plains","minecraft:desert","minecraft:forest"],"rows":[[0,1,1,1,2,1]]}}}
				""");

		WorldgenData.BiomeRec hit = WorldgenData.load(file, TestPackages.KEY).nearestBiome(
				List.of("minecraft:plains", "minecraft:forest"), 80, 0, false);

		assertEquals(new WorldgenData.BiomeRec("minecraft:forest", 128, 0), hit);
	}

	private static Path gzip(String json) throws IOException {
		return TestPackages.xfg(json);
	}
}
