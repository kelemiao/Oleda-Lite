package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.Comparator;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class FindResultsTest {

	@Test
	void structureRankingReturnsFourClosestByXZRegardlessOfY() {
		WorldgenData.StructRec farLowY = new WorldgenData.StructRec("test:far", "test:set", 50, -64, 0, "");
		WorldgenData.StructRec nearHighY = new WorldgenData.StructRec("test:near", "test:set", 1, 320, 0, "");
		WorldgenData.StructRec second = new WorldgenData.StructRec("test:second", "test:set", 2, 0, 0, "");
		WorldgenData.StructRec third = new WorldgenData.StructRec("test:third", "test:set", 3, 0, 0, "");
		WorldgenData.StructRec fourth = new WorldgenData.StructRec("test:fourth", "test:set", 4, 0, 0, "");

		assertEquals(List.of(nearHighY, second, third, fourth),
				FindResults.nearestStructures(List.of(farLowY, fourth, third, nearHighY, second), 0, 0, 4));
	}

	@Test
	void structureGridRadiusQueryIsItemForItemTheFullScan() throws Exception {
		java.util.Random random = new java.util.Random(20261212L);
		StringBuilder json = new StringBuilder("""
				{"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},"structures":[""");
		for (int i = 0; i < 900; i++) {
			// every seventh record sits on the same spot: equal keys must keep their list order
			int x = i % 7 == 0 ? 0 : random.nextInt(9000) - 4500;
			int z = i % 7 == 0 ? 0 : random.nextInt(9000) - 4500;
			if (i > 0) json.append(',');
			json.append("{\"id\":\"test:s\",\"set\":\"test:set\",\"x\":").append(x)
					.append(",\"y\":64,\"z\":").append(z).append(",\"region\":\"r\"}");
		}
		json.append("""
					],"biomes":{"inner":{"bounds":{"minX":0,"minZ":0,"maxX":0,"maxZ":0},"step":64,
					"ids":["minecraft:plains"],"rows":[[0,1]]}}}""");
		WorldgenData data = WorldgenData.load(TestPackages.xfg(json.toString()), TestPackages.KEY);
		List<WorldgenData.StructRec> all = data.allStructures();
		assertNull(data.structureIndicesNear(0, 0, 2048), "the grid is built in the background on first use");
		int[] ready = null;
		for (int wait = 0; wait < 500 && ready == null; wait++) {
			Thread.sleep(10);
			ready = data.structureIndicesNear(0, 0, 2048);
		}
		assertNotNull(ready, "the grid becomes available");
		for (int round = 0; round < 400; round++) {
			double px = random.nextDouble() * 12000 - 6000, pz = random.nextDouble() * 12000 - 6000;
			double radius = round % 4 == 0 ? 2048 : round % 4 == 1 ? 0 : random.nextDouble() * 3000;
			double r2 = radius * radius;
			List<WorldgenData.StructRec> expected = new ArrayList<>(), actual = new ArrayList<>();
			for (WorldgenData.StructRec s : all) {
				double dx = s.x() - px, dz = s.z() - pz;
				if (dx * dx + dz * dz <= r2) expected.add(s);
			}
			int[] candidates = data.structureIndicesNear(px, pz, radius);
			assertNotNull(candidates);
			for (int index : candidates) {
				WorldgenData.StructRec s = all.get(index);
				double dx = s.x() - px, dz = s.z() - pz;
				if (dx * dx + dz * dz <= r2) actual.add(s);
			}
			assertEquals(expected.size(), actual.size());
			for (int i = 0; i < expected.size(); i++) assertSame(expected.get(i), actual.get(i));
		}
	}

	@Test
	void nearestStructuresIsItemForItemTheStableSortPrefix() {
		java.util.Random random = new java.util.Random(20261212L);
		for (int round = 0; round < 400; round++) {
			List<WorldgenData.StructRec> source = new ArrayList<>();
			int size = random.nextInt(40);
			for (int i = 0; i < size; i++) {
				// tiny coordinate range on purpose: ties and equal keys happen all the time
				source.add(new WorldgenData.StructRec(random.nextBoolean() ? "test:a" : "test:b", "test:set",
						random.nextInt(5) * 3 - 6, random.nextInt(2) * 320 - 64, random.nextInt(5) * 3 - 6, ""));
			}
			int limit = random.nextInt(12);
			List<WorldgenData.StructRec> expected = source.stream()
					.sorted(Comparator.comparingDouble((WorldgenData.StructRec hit) -> FindResults.distanceSquared(hit.x(), hit.z(), 3.5, -2.5))
							.thenComparingInt(WorldgenData.StructRec::x)
							.thenComparingInt(WorldgenData.StructRec::z)
							.thenComparing(WorldgenData.StructRec::id)
							.thenComparing(WorldgenData.StructRec::set))
					.limit(limit)
					.toList();
			List<WorldgenData.StructRec> actual = FindResults.nearestStructures(source, 3.5, -2.5, limit);
			assertEquals(expected.size(), actual.size());
			for (int i = 0; i < expected.size(); i++) assertSame(expected.get(i), actual.get(i));
		}
	}

	@Test
	void biomeRankingReturnsFourClosestAcrossCategoryLeaves() throws Exception {
		WorldgenData data = WorldgenData.load(TestPackages.xfg("""
				{"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},"structures":[],"biomes":{
					"inner":{"bounds":{"minX":0,"minZ":0,"maxX":256,"maxZ":0},"step":64,
					"ids":["minecraft:plains","minecraft:desert","minecraft:forest"],
					"rows":[[0,1,1,2,0,1,1,1]]}
				}}
				"""), TestPackages.KEY);

		assertEquals(List.of(
					new WorldgenData.BiomeRec("minecraft:plains", 0, 0),
					new WorldgenData.BiomeRec("minecraft:desert", 64, 0),
					new WorldgenData.BiomeRec("minecraft:desert", 128, 0),
					new WorldgenData.BiomeRec("minecraft:plains", 192, 0)),
				FindResults.nearestBiomes(data, List.of("minecraft:plains", "minecraft:desert"), 0, 0, false, 4));
	}

	@Test
	void biomeRankingCanUseAnOuterOnlyLeafWhenTheInnerGridHasNoMatch() throws Exception {
		WorldgenData data = WorldgenData.load(TestPackages.xfg("""
				{"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},"structures":[],"biomes":{
					"inner":{"bounds":{"minX":0,"minZ":0,"maxX":0,"maxZ":0},"step":64,
					"ids":["minecraft:plains"],"rows":[[0,1]]},
					"outer":{"bounds":{"minX":35064,"minZ":0,"maxX":35064,"maxZ":0},"step":64,
					"ids":["minecraft:desert"],"rows":[[0,1]]}
				}}
				"""), TestPackages.KEY);

		assertEquals(List.of(new WorldgenData.BiomeRec("minecraft:desert", 35064, 0)),
				FindResults.nearestBiomes(data, List.of("minecraft:desert"), 0, 0, false, 4));
	}
}
