package cn.oleda.find;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/** 纯 X/Z 最近结果排序，供查找命令和世界索引查询共用。 */
public final class FindResults {

	private FindResults() {
	}

	public static List<WorldgenData.StructRec> nearestStructures(List<WorldgenData.StructRec> source,
			double originX, double originZ, int limit) {
		Comparator<WorldgenData.StructRec> order = Comparator.comparingDouble(
				(WorldgenData.StructRec hit) -> distanceSquared(hit.x(), hit.z(), originX, originZ))
				.thenComparingInt(WorldgenData.StructRec::x)
				.thenComparingInt(WorldgenData.StructRec::z)
				.thenComparing(WorldgenData.StructRec::id)
				.thenComparing(WorldgenData.StructRec::set);
		if (limit <= 0) return List.of();
		if (limit >= source.size()) return source.stream().sorted(order).toList();
		if (limit == 1) {
			WorldgenData.StructRec best = null;
			for (WorldgenData.StructRec hit : source) {
				if (best == null || order.compare(hit, best) < 0) best = hit;
			}
			return List.of(best);
		}
		// 只要最好的 limit 个:维护一个大小为 limit 的堆,不给整表排序。
		// 堆里带上原始下标做最后一级比较,结果与「稳定排序后取前 limit 个」逐项相同。
		// 队头是堆里最差的那个(比较器整体取反);新来的一旦比队头好,就把队头换掉。
		Comparator<Map.Entry<Integer, WorldgenData.StructRec>> worstFirst = Comparator
				.<Map.Entry<Integer, WorldgenData.StructRec>, WorldgenData.StructRec>comparing(Map.Entry::getValue, order)
				.thenComparingInt(Map.Entry::getKey)
				.reversed();
		PriorityQueue<Map.Entry<Integer, WorldgenData.StructRec>> best = new PriorityQueue<>(limit, worstFirst);
		for (int i = 0; i < source.size(); i++) {
			Map.Entry<Integer, WorldgenData.StructRec> candidate = Map.entry(i, source.get(i));
			if (best.size() < limit) best.add(candidate);
			else if (worstFirst.compare(candidate, best.peek()) > 0) {
				best.poll();
				best.add(candidate);
			}
		}
		WorldgenData.StructRec[] nearest = new WorldgenData.StructRec[best.size()];
		for (int i = nearest.length; i-- > 0; ) nearest[i] = best.poll().getValue();
		return List.of(nearest);
	}

	static List<WorldgenData.BiomeRec> nearestBiomes(WorldgenData data, List<String> ids,
			int originX, int originZ, boolean inNether, int limit) {
		return data.nearestBiomes(ids, originX, originZ, inNether, limit);
	}

	static double distanceSquared(int x, int z, double originX, double originZ) {
		double dx = x - originX;
		double dz = z - originZ;
		return dx * dx + dz * dz;
	}
}
