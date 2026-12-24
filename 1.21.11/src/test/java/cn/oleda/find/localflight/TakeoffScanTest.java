package cn.oleda.find.localflight;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 起飞扫描形状判据单测(纯 AABB 数学,无需 Level):细杆剔除 + 矮小放行。 */
class TakeoffScanTest {

	@Test
	void fullBlockHasFullFootprint() {
		assertTrue(TakeoffScan.fullFootprint(new AABB(0, 0, 0, 1, 1, 1)));
	}

	@Test
	void bottomSlabKeepsFootprint() {
		assertTrue(TakeoffScan.fullFootprint(new AABB(0, 0, 0, 1, 0.5, 1)));
	}

	@Test
	void snowLayerKeepsFootprint() {
		assertTrue(TakeoffScan.fullFootprint(new AABB(0, 0, 0, 1, 0.125, 1)));
	}

	@Test
	void glassPaneHasNoFootprint() {
		// 未连接玻璃板:中心柱 + 细臂,XZ 占不满
		assertFalse(TakeoffScan.fullFootprint(new AABB(0.375, 0, 0.375, 0.625, 1, 0.625)));
	}

	@Test
	void chainHasNoFootprint() {
		assertFalse(TakeoffScan.fullFootprint(new AABB(0.375, 0, 0.375, 0.625, 1, 0.625)));
	}

	@Test
	void grassIsLow() {
		assertTrue(TakeoffScan.lowShape(new AABB(0.1, 0, 0.1, 0.9, 0.2, 0.9), 0.25));
	}

	@Test
	void slabIsNotLowForHead() {
		assertFalse(TakeoffScan.lowShape(new AABB(0, 0, 0, 1, 0.5, 1), 0.25));
	}

	@Test
	void slabIsSteppableForFeet() {
		assertTrue(TakeoffScan.lowShape(new AABB(0, 0, 0, 1, 0.5, 1), 0.6));
	}

	@Test
	void incrementalSessionFinishesWithNoLevelData() {
		// 无 Level 时无法评估方块：会话应当在小额预算下推进并最终结束，而不是抛异常/死循环。
		TakeoffScan.Session s = new TakeoffScan.Session(BlockPos.ZERO);
		long deadline = System.currentTimeMillis() + 2L;
		TakeoffScan.Spot r = null;
		int guard = 0;
		while (r == null && !s.done && guard++ < 1000) {
			r = s.step(null, deadline);
		}
		assertTrue(s.done, "会话必须在有限步内结束");
		assertNull(r);
		assertNull(s.result);
	}

	/** 全部可站、全部净空的平地:只用来验证跳过逻辑本身。 */
	private static TakeoffScan.Terrain openGround() {
		return new TakeoffScan.Terrain() {
			public int maxY() { return 320; }
			public boolean loaded(BlockPos pos) { return true; }
			public boolean standable(BlockPos pos) { return true; }
			public boolean blocked(BlockPos pos, boolean feet) { return false; }
			public java.util.List<AABB> collisions(BlockPos pos) { return java.util.List.of(); }
		};
	}

	@Test
	void excludedTakeoffSpotIsSkippedButStillExpanded() {
		BlockPos origin = new BlockPos(0, 64, 0);
		TakeoffScan.Spot plain = new TakeoffScan.Session(origin).stepTerrain(openGround(), Long.MAX_VALUE);
		assertEquals(origin, plain.pos, "脚下有净空时直接选脚下");
		TakeoffScan.Session session = new TakeoffScan.Session(origin, java.util.Set.of(origin.asLong()));
		TakeoffScan.Spot spot = session.stepTerrain(openGround(), Long.MAX_VALUE);
		assertTrue(spot != null && spot.clearanceOk && !origin.equals(spot.pos),
				"对准失败过的点不能再选,但要能经由它找到相邻的下一个");
	}

	@Test
	void fullBlockIsNotLow() {
		assertFalse(TakeoffScan.lowShape(new AABB(0, 0, 0, 1, 1, 1), 0.6));
	}

	/** 方格世界(2026-12-20):哪些坐标是实心整块、哪些柱头顶没有挡板,由每个测试自己给。 */
	private static class Grid implements TakeoffScan.Terrain {
		private final java.util.function.Predicate<BlockPos> solid;
		/** 头顶通透的柱(x, z);其余的柱在 y=10 有一块挡板,当不了起飞点。(包内可见:下面的匿名子类要读它) */
		final java.util.Set<Long> openColumns;

		Grid(java.util.function.Predicate<BlockPos> solid, long... openColumns) {
			this.solid = solid;
			java.util.Set<Long> columns = new java.util.HashSet<>();
			for (long key : openColumns) columns.add(key);
			this.openColumns = columns;
		}

		static long column(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }
		static boolean at(BlockPos p, int x, int y, int z) {
			return p.getX() == x && p.getY() == y && p.getZ() == z;
		}

		public int maxY() { return 320; }
		public boolean loaded(BlockPos pos) { return true; }
		public boolean standable(BlockPos pos) { return solid.test(pos); }
		public boolean blocked(BlockPos pos, boolean feet) { return solid.test(pos); }
		public java.util.List<AABB> collisions(BlockPos pos) {
			boolean hit = solid.test(pos)
					|| (pos.getY() == 10 && !openColumns.contains(column(pos.getX(), pos.getZ())));
			return hit ? java.util.List.of(new AABB(0, 0, 0, 1, 1, 1)) : java.util.List.of();
		}
	}

	/** 从 (0,0,0) 扫到底(起点在 (0,0,0),起点那根柱不通透)。 */
	private static TakeoffScan.Spot scan(TakeoffScan.Terrain terrain) {
		TakeoffScan.Session session = new TakeoffScan.Session(new BlockPos(0, 0, 0));
		while (!session.done) session.stepTerrain(terrain, System.currentTimeMillis() + 60_000L);
		return session.result;
	}

	/** 地面在 y=-1,只有 (1, z=1) 那根柱是深 20 格的竖井(井底 y=-21)。 */
	private static Grid wellTerrain(long... openColumns) {
		return new Grid(p -> {
			boolean well = p.getX() == 1 && p.getZ() == 1;
			return p.getY() == (well ? -21 : -1);
		}, openColumns);
	}

	@Test
	void aDeepDropRightNextToYouLosesToALevelSpotTenStepsAway() {
		// 主人(2026-12-20):「落差最低,距离最近的」「把落差距离(高度)算 1.2 步」。
		// 井底 1 步就到,但低 20 格:1 + 1.2×20 = 25 步;同高度走 10 步的点只有 10 步。
		TakeoffScan.Spot spot = scan(wellTerrain(Grid.column(1, 1), Grid.column(10, 0)));
		assertEquals(new BlockPos(10, 0, 0), spot.pos);
		assertEquals(10, spot.steps);
		assertEquals(10.0, spot.cost, 1e-9);
	}

	@Test
	void theWellBottomIsTakenWhenNothingFlatterIsAround() {
		TakeoffScan.Spot spot = scan(wellTerrain(Grid.column(1, 1)));
		assertEquals(new BlockPos(1, -20, 1), spot.pos);
		assertEquals(1, spot.steps);
		assertEquals(25.0, spot.cost, 1e-9);
	}

	/** x ≤ 0 地面 y=-1,x ≥ 1 低一格(地面 y=-2)。 */
	private static Grid stepDownTerrain(long... openColumns) {
		return new Grid(p -> p.getY() == (p.getX() <= 0 ? -1 : -2), openColumns);
	}

	@Test
	void oneBlockDownOneStepAwayBeatsALevelSpotThreeStepsAway() {
		// 2.2 步(1 + 1.2)对 3.0 步:取低一格的
		assertEquals(new BlockPos(1, -1, 0),
				scan(stepDownTerrain(Grid.column(1, 0), Grid.column(0, 3))).pos);
	}

	@Test
	void aLevelSpotTwoStepsAwayBeatsOneBlockDownOneStepAway() {
		// 2.0 步对 2.2 步:取同高度的
		assertEquals(new BlockPos(0, 0, 2),
				scan(stepDownTerrain(Grid.column(1, 0), Grid.column(0, 2))).pos);
	}

	@Test
	void equalCostSpotsAreDecidedByPositionSoTheChoiceIsRepeatable() {
		// 两个同代价的通透点:按坐标定先后(打包后的位置值小的先),同一片地形每次选的是同一个点,
		// 不看出队队列内部恰好怎么排。每一对都是同一步数(1 步 / 2 步 / 3 步)
		int[][] pairs = {{0, 3, 3, 0}, {0, 1, 1, 0}, {0, -1, 0, 1}, {-1, 0, 0, 1},
				{2, 1, 1, 2}, {0, -2, 0, 2}, {0, 1, 1, 1}, {0, -1, 1, 1}};
		for (int[] q : pairs) {
			BlockPos a = new BlockPos(q[0], 0, q[1]), b = new BlockPos(q[2], 0, q[3]);
			BlockPos want = a.asLong() < b.asLong() ? a : b;
			assertEquals(want, scan(new Grid(p -> p.getY() == -1, Grid.column(q[0], q[1]), Grid.column(q[2], q[3]))).pos,
					"pair " + q[0] + "," + q[1] + " / " + q[2] + "," + q[3]);
		}
	}

	/**
	 * x=1,z=1 那根柱是深 5 格的井(井底 y=-6);可以在 y=-3 挂一块屋檐(overheadX=2 是挂在旁边的柱上)。
	 * 屋檐按「细杆」处理:挡下落(挡人),但站不上去 —— 否则人能站在屋檐上,那格照样通透,测的就不是井底了。
	 */
	private static Grid wellWithOverhead(boolean overhead, int overheadX) {
		java.util.function.Predicate<BlockPos> plate = p -> overhead && Grid.at(p, overheadX, -3, 1);
		java.util.function.Predicate<BlockPos> solid = p -> {
			boolean well = p.getX() == 1 && p.getZ() == 1;
			if (well && p.getY() == -6) return true;
			if (plate.test(p)) return true;
			return p.getY() == -1 && !well;
		};
		return new Grid(solid, Grid.column(1, 1), Grid.column(0, 10)) {
			@Override
			public boolean standable(BlockPos pos) { return solid.test(pos) && !plate.test(pos); }
			@Override
			public java.util.List<AABB> collisions(BlockPos pos) {
				// 屋檐贴在格子边上、不进净空柱:井底照样算头顶通透,只靠「下落柱」这条规则把它挡在外面
				// (不这样写,屋檐自己就把井底的头顶通透挡掉了,测不到下落柱那条规则)
				boolean hit = (solid.test(pos) && !plate.test(pos))
						|| (pos.getY() == 10 && !openColumns.contains(column(pos.getX(), pos.getZ())));
				return hit ? java.util.List.of(new AABB(0, 0, 0, 1, 1, 1)) : java.util.List.of();
			}
		};
	}

	@Test
	void aLandingUnderAnOverheadIsNotReachable() {
		// 井底本身 7 步(1 + 1.2×5),比走 10 步的平地近;但井口正上方有屋檐,人掉不下去,只能舍它
		assertEquals(new BlockPos(0, 0, 10), scan(wellWithOverhead(true, 1)).pos);
	}

	@Test
	void theSameLandingWithoutAnOverheadIsTaken() {
		TakeoffScan.Spot spot = scan(wellWithOverhead(false, 1));
		assertEquals(new BlockPos(1, -5, 1), spot.pos);
		assertEquals(7.0, spot.cost, 1e-9);
	}

	@Test
	void anOverheadNextToTheFallColumnDoesNotMatter() {
		assertEquals(new BlockPos(1, -5, 1), scan(wellWithOverhead(true, 2)).pos);
	}

	@Test
	void aCellTheFirstNeighbourCannotEnterIsStillTriedFromTheNext() {
		// 起点第一个去试 (1,-3,0):要掉 3 格,下落柱里 y=-1 有一块挡板,被挡回来。
		// 从低两格的 (0,-2,1) 那边只差一格、不经过挡板,进得去 —— 这个格子不能因为第一次失败就丢了。
		// 挡板按「细杆」处理:挡下落(挡人),但站不上去(柱 (1,0) 里通透的只有井底那一格)。
		java.util.function.Predicate<BlockPos> solid = p -> {
			if (Grid.at(p, 1, -4, 0) || Grid.at(p, 1, -1, 0) || Grid.at(p, 0, -3, 1)) return true;
			return p.getY() == -1 && !Grid.at(p, 1, -1, 0) && !Grid.at(p, 0, -1, 1);
		};
		Grid terrain = new Grid(solid, Grid.column(1, 0)) {
			@Override
			public boolean standable(BlockPos pos) { return solid.test(pos) && !Grid.at(pos, 1, -1, 0); }
			@Override
			public java.util.List<AABB> collisions(BlockPos pos) {
				// 那块挡板贴在格子边上,不进 0.8 宽的净空柱:它挡下落,不挡头顶通透
				return pos.getY() == 10 && !openColumns.contains(column(pos.getX(), pos.getZ()))
						? java.util.List.of(new AABB(0, 0, 0, 1, 1, 1)) : java.util.List.of();
			}
		};
		TakeoffScan.Spot spot = scan(terrain);
		assertEquals(new BlockPos(1, -3, 0), spot.pos);
		assertEquals(2, spot.steps);
		assertEquals(5.6, spot.cost, 1e-9);   // 3.4(斜着下两格) + 2.2(斜着下一格)
	}

	@Test
	void theSessionSaysWhyItStopped() {
		TakeoffScan.Session noWorld = new TakeoffScan.Session(BlockPos.ZERO);
		noWorld.stepTerrain(null, Long.MAX_VALUE);
		assertEquals(TakeoffScan.Session.Stop.NO_WORLD, noWorld.stop());

		TakeoffScan.Session open = new TakeoffScan.Session(BlockPos.ZERO);
		open.stepTerrain(new Grid(p -> p.getY() == -1, Grid.column(0, 0)), Long.MAX_VALUE);
		assertEquals(TakeoffScan.Session.Stop.FOUND, open.stop());

		// 3×3 的封死房间:9 个格子都走遍了也没有,要报「扫完」而不是「还在扫」
		Grid room = new Grid(p -> p.getY() == -1
				|| ((Math.abs(p.getX()) >= 2 || Math.abs(p.getZ()) >= 2) && (p.getY() == 0 || p.getY() == 1)));
		TakeoffScan.Session sealed = new TakeoffScan.Session(BlockPos.ZERO);
		while (!sealed.done) sealed.stepTerrain(room, System.currentTimeMillis() + 60_000L);
		assertEquals(TakeoffScan.Session.Stop.EXHAUSTED, sealed.stop());
		// 扫完也没有通透的:退回备选(能站但不通透 —— 这里是起点自己),调用方按「没找到」处理
		assertEquals(BlockPos.ZERO, sealed.result.pos);
		assertFalse(sealed.result.clearanceOk);
		assertEquals(9, sealed.nodes());
	}

	@Test
	void theNodeBudgetCoversAFlatAreaOfTheWholeRadius() {
		// 2026-12-20:平地上 96 格半径的方框是 193×193 个可站格,旧上限 20000 扫不到边
		assertTrue(TakeoffScan.NODE_CAP > 193 * 193);
	}

	@Test
	void aCellSupersededByACheaperRoadIsDecidedOnlyOnce() {
		// 2026-12-20:按代价排序后,一个格子可能先从贵的方向登记、后被便宜的路取代;队列里那条旧账出队时必须跳过,
		// 否则同一个格子被定案两次(已扫格数虚高,节点上限提前到)。
		// 平地 y=-1 上 (0,0,0) → (1,0,0) → (2,0,1);(0,-1,1) 低一格;(1,-2,2) 低两格、它上方整根柱是空的。
		// (1,-2,2) 先从 (2,0,1) 登记成 5.4 步(隔一格掉两格),后来 (0,-1,1) 那边只要 4.4 步:取 4.4,只定案一次。
		int[][] free = {{0, 0, 0}, {0, 1, 0}, {1, 0, 0}, {1, 1, 0}, {2, 0, 1}, {2, 1, 1},
				{0, -1, 1}, {0, 0, 1}, {1, -2, 2}, {1, -1, 2}, {1, 0, 2}};
		java.util.Set<Long> air = new java.util.HashSet<>();
		for (int[] c : free) air.add(new BlockPos(c[0], c[1], c[2]).asLong());
		java.util.function.Predicate<BlockPos> solid = p -> {
			if (p.getX() == 1 && p.getZ() == 2 && p.getY() >= -2) return false;
			return !air.contains(p.asLong());
		};
		TakeoffScan.Session session = new TakeoffScan.Session(new BlockPos(0, 0, 0));
		while (!session.done) session.stepTerrain(new Grid(solid), System.currentTimeMillis() + 60_000L);
		assertEquals(TakeoffScan.Session.Stop.EXHAUSTED, session.stop());
		assertEquals(5, session.nodes());   // 能站的 5 个格子各一次;(1,-2,2) 那条 5.4 的旧账不算
		TakeoffScan.Spot spot = scan(new Grid(solid, Grid.column(1, 2)));
		assertEquals(new BlockPos(1, -2, 2), spot.pos);
		assertEquals(2, spot.steps);
		assertEquals(4.4, spot.cost, 1e-9);
	}
}
