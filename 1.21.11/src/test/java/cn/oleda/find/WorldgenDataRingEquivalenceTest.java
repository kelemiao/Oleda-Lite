package cn.oleda.find;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 环形扩散最近查找（BiomeGrid.nearest）与重构前全表扫描的逐位等价性验证：
 * 随机网格（含 RLE 空洞）、随机起点（格内/境外/角落）、outerOnly 开关、limit 1~4。
 */
class WorldgenDataRingEquivalenceTest {

	private static WorldgenData.BiomeGrid grid(Random r, int minX, int minZ, int cols, int rows, int step, List<String> ids) {
		List<int[]> runs = new ArrayList<>();
		for (int row = 0; row < rows; row++) {
			List<Integer> flat = new ArrayList<>();
			int col = 0;
			while (col < cols) {
				int id = r.nextInt(ids.size() + 2) - 2; // 含 -1/-2 空洞槽位
				int len = Math.min(cols - col, 1 + r.nextInt(6));
				flat.add(id);
				flat.add(len);
				col += len;
			}
			int[] arr = new int[flat.size()];
			for (int i = 0; i < arr.length; i++) arr[i] = flat.get(i);
			runs.add(arr);
		}
		return new WorldgenData.BiomeGrid(minX, minZ, minX + (cols - 1) * step, minZ + (rows - 1) * step,
				step, ids, runs, cols);
	}

	/** 参照实现：与重构前的全表扫描语义一致（经公开 API 逐格枚举）。 */
	private static List<WorldgenData.BiomeRec> brute(WorldgenData.BiomeGrid g, Set<String> targets,
			int originX, int originZ, boolean outerOnly, int limit) {
		Comparator<WorldgenData.BiomeRec> order = Comparator
				.comparingLong((WorldgenData.BiomeRec b) -> {
					long dx = (long) b.x() - originX, dz = (long) b.z() - originZ;
					return dx * dx + dz * dz;
				})
				.thenComparingInt(WorldgenData.BiomeRec::x)
				.thenComparingInt(WorldgenData.BiomeRec::z)
				.thenComparing(WorldgenData.BiomeRec::id);
		List<WorldgenData.BiomeRec> hits = new ArrayList<>();
		for (int z = g.minZ; z <= g.maxZ; z += g.step) {
			for (int x = g.minX; x <= g.maxX; x += g.step) {
				String name = g.biomeNameAt(x, z);
				if (name == null || !targets.contains(name)) continue;
				if (outerOnly && Math.abs(x) <= WorldgenData.INNER_LIMIT && Math.abs(z) <= WorldgenData.INNER_LIMIT) continue;
				hits.add(new WorldgenData.BiomeRec(name, x, z));
			}
		}
		return hits.stream().sorted(order).limit(Math.max(0, limit)).toList();
	}

	@Test
	void ringSearchMatchesBruteForceOnRandomGrids() {
		Random r = new Random(20260826L);
		for (int caseIndex = 0; caseIndex < 300; caseIndex++) {
			int step = 64;
			int cols = 3 + r.nextInt(20);
			int rows = 3 + r.nextInt(20);
			int minX = -(r.nextInt(9)) * step;
			int minZ = -(r.nextInt(9)) * step;
			List<String> ids = List.of("minecraft:plains", "minecraft:desert", "minecraft:river", "minecraft:jungle");
			WorldgenData.BiomeGrid g = grid(r, minX, minZ, cols, rows, step, ids);
			int ox = minX + (r.nextInt(cols + 6) - 3) * step + r.nextInt(step);
			int oz = minZ + (r.nextInt(rows + 6) - 3) * step + r.nextInt(step);
			Set<String> targets = new LinkedHashSet<>();
			for (String id : ids) {
				if (r.nextBoolean()) targets.add(id);
			}
			if (targets.isEmpty()) targets.add(ids.get(0));
			boolean outerOnly = r.nextBoolean();
			int limit = 1 + r.nextInt(4);
			List<String> targetList = List.copyOf(targets);

			assertEquals(brute(g, targets, ox, oz, outerOnly, limit),
					g.nearest(targetList, ox, oz, outerOnly, limit),
					"case " + caseIndex + " grid[" + cols + "x" + rows + "@" + minX + "," + minZ
							+ "] origin(" + ox + "," + oz + ") outer=" + outerOnly + " limit=" + limit);
		}
	}
}
