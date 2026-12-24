package cn.oleda.find.localflight;

import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;

/**
 * 起飞点扫描(obfs 移植,参照 bot elytra-pilot findTakeoffSpot/checkTakeoffClearance):
 * 8 向走达搜索(爬升 ≤1 / 坠落 ≤20)找最优的"可站立地面 + 400 格净空"的露天格。(〇.9.20 放宽:有碰撞即可——雪层/台阶/半砖/冰都算,仅排除空气/液体/蜘蛛网;身体与净空柱以整块碰撞为准)
 * 常量与 bot 完全一致。
 * 〇.9.34 收紧(实测教训:obfs 某处全是非完整方块——玻璃板/铁链/半木板,旧判据照单全收,
 * 自家 Baritone 锁了破坏/放置根本走不过去,连续放弃 3 次 abort):可站立要求碰撞占满整格 XZ
 * 投影(半砖/台阶/雪层/地毯保留,玻璃板/栅栏/铁链等细杆剔除);寻路挡路改严格版,矮小可踩物放行。
 *
 * <p>2026-12-20(主人:「取所有可选点落差最低,距离最近的」「把落差距离(高度)算 1.2 步」):不再按步数取
 * 第一个,而是按代价取最小的 —— 每走一步算 1 步,这一步每格高度差再加 {@link #HEIGHT_STEP_COST} 步。
 * 按代价从小到大去找,第一个头顶通透的格子就是最优的,不必真把所有点都比一遍。同日主人还同意:
 * 下落要一路掉得到落点,不能只看落点。
 */
public final class TakeoffScan {

	/** 需要的头顶净空(bot TAKEOFF_CLEARANCE=400;客户端视距可能不足,按可见世界高计划,实际以 maxY 为上限)。 */
	public static final int CLEARANCE = 400;
	/** 搜索水平半径(bot TAKEOFF_BFS_RADIUS*4=96)。 */
	public static final int RADIUS = 96;
	public static final int STEP_UP_MAX = 1;
	/** 一格最多向下多少(主人 2026-12-20:「obfs扫描和选择落差保持20」)。 */
	public static final int DROP_MAX = 20;
	/**
	 * 一次扫描最多定案多少个格子。2026-12-20 从 20000 提到 60000:平地上 96 格半径的方框就有
	 * 193×193 ≈ 3.7 万个可站格,旧上限扫不到边就停了。再大的地方仍由调用方的重试窗口兜底,
	 * 停止原因会如实报 {@link Session.Stop#NODE_CAP}。
	 */
	public static final int NODE_CAP = 60_000;
	public static final long TIME_BUDGET_MS = 600;
	/** 每格高度差折算多少步(主人 2026-12-20:「把落差距离(高度)算 1.2 步」)。 */
	public static final double HEIGHT_STEP_COST = 1.2;

	private TakeoffScan() {
	}

	/** 扫描结果。 */
	public static final class Spot {
		public BlockPos pos;
		public boolean clearanceOk;
		/** 走到这个点要几步(诊断日志用;未找到时为 0)。 */
		public int steps;
		/** 走到这个点的代价,单位步(诊断日志用;未找到时为 0)。 */
		public double cost;
	}

	/**
	 * 从玩家当前位置找起飞点。返回 null = 找不到(玩家需要自己挪位置)。
	 * 实现基于 Level.getBlockState——客户端主线程,已加载区块内安全;
	 * 未加载区块返回的 blockState 一律视为不可走(天然边界)。
	 */
	public static Spot find(Level level, BlockPos from) {
		// 兼容入口：单次跑满预算（命令/测试用）。游戏内请用增量版 {@link Session}，
		// 把同一份预算摊到多帧，避免选点进飞行那一瞬间卡住主线程（2026-10-22）。
		Session s = new Session(from);
		Spot r;
		do {
			r = s.step(level, System.currentTimeMillis() + TIME_BUDGET_MS);
		} while (r == null && !s.done);
		return s.result;
	}

	/**
	 * 增量扫描会话：每次 {@link #step} 只吃 {@code budgetMs} 毫秒的主线程时间，
	 * 没找到就留到下一 tick 继续。搜索状态（待定案队列 / 各格已知最小代价 / 备选）跨帧保留，
	 * 结果与一次性 {@link #find} 完全一致。
	 *
	 * <p>2026-10-22：用户报「选点后进入飞行瞬间卡顿」。旧实现单帧最多 600ms 的
	 * 方块读取 + 净空扫描，正是卡顿来源；现在每帧 4ms，起飞点稍晚一两帧出来，
	 * 但画面不再顿。
	 */
	public static final class Session {
		/** 这一轮为什么停下（诊断日志用）。 */
		public enum Stop { SCANNING, FOUND, EXHAUSTED, NODE_CAP, NO_WORLD }

		/** 待定案的格子：位置、已知最小代价（单位 0.2 步）、走到这里用的步数。 */
		private record Open(BlockPos pos, long cost, int steps) implements Comparable<Open> {
			@Override
			public int compareTo(Open other) {
				int byCost = Long.compare(cost, other.cost);
				return byCost != 0 ? byCost : Long.compare(pos.asLong(), other.pos.asLong());
			}
		}

		private final BlockPos from;
		/** 到不了 / 对准失败过的起飞点:评估后跳过,不作为结果(仍可经由它继续向外搜)。 */
		private final java.util.Set<Long> exclude;
		/** 各格目前已知的最小代价（单位 0.2 步）;按这个代价定案过的格子不会再入队。 */
		private final Map<Long, Long> best = new HashMap<>();
		private final PriorityQueue<Open> open = new PriorityQueue<>();
		private Spot fallback;
		/** 最终结果（找到 / 用尽上限后为备选或 null）。 */
		public Spot result;
		/** 会话是否结束（有结果或已放弃）。 */
		public boolean done;
		private int nodes;
		private Stop stop = Stop.SCANNING;

		public Session(BlockPos from) {
			this(from, java.util.Set.of());
		}

		/** 同上,但跳过 {@code exclude} 里的格子。 */
		public Session(BlockPos from, java.util.Set<Long> exclude) {
			this.from = from;
			this.exclude = exclude;
			best.put(from.asLong(), 0L);
			open.add(new Open(from, 0L, 0));
		}

		/** 已定案的节点数（诊断用）。 */
		public int nodes() {
			return nodes;
		}

		/** 这次扫描的起点（换点续扫时玩家已经走开,调用方按它而不是按脚下位置认会话）。 */
		public long fromLong() {
			return from.asLong();
		}

		/** 为什么停下;还在扫时为 {@link Stop#SCANNING}。 */
		public Stop stop() {
			return stop;
		}

		/**
		 * 推进一小段。返回非 null = 已找到（同时写入 {@link #result}）；
		 * 返回 null 时看 {@link #done} 判断是否已放弃。
		 */
		public Spot step(Level level, long deadlineMs) {
			return stepTerrain(level == null ? null : new LevelTerrain(level), deadlineMs);
		}

		Spot stepTerrain(Terrain level, long deadlineMs) {
			if (done) return result;
			if (level == null) {
				// 世界不可用（退出中/加载中）：直接结束，调用方按「找不到」处理
				result = null;
				done = true;
				stop = Stop.NO_WORLD;
				return null;
			}
			while (!open.isEmpty()) {
				if (nodes >= NODE_CAP) {
					result = fallback;
					done = true;
					stop = Stop.NODE_CAP;
					return null;
				}
				if (System.currentTimeMillis() > deadlineMs) return null;
				Open cur = open.poll();
				if (cur.cost() != best.getOrDefault(cur.pos().asLong(), Long.MAX_VALUE)) continue;   // 已被更便宜的路取代
				nodes++;
				BlockPos pos = cur.pos();
				Site site = inspectSite(level, pos);
				if (site != null && exclude.contains(pos.asLong())) site = null;
				if (site != null) {
					if (site.clearanceOk) {
						// 代价从小到大出队:第一个头顶通透的格子就是最优的起飞点
						Spot s = new Spot();
						s.pos = pos;
						s.clearanceOk = true;
						s.steps = cur.steps();
						s.cost = cur.cost() / 5.0;
						result = s;
						done = true;
						stop = Stop.FOUND;
						return s;
					}
					if (fallback == null) {
						// 净空不足但可站立:记为备选
						fallback = new Spot();
						fallback.pos = pos;
						fallback.clearanceOk = false;
					}
				}
				// 8 向扩展
				for (int dx = -1; dx <= 1; dx++) {
					for (int dz = -1; dz <= 1; dz++) {
						if (dx == 0 && dz == 0) continue;
						for (int dy = -DROP_MAX; dy <= STEP_UP_MAX; dy++) {
							BlockPos next = pos.offset(dx, dy, dz);
							if (Math.abs(next.getX() - from.getX()) > RADIUS) continue;
							if (Math.abs(next.getZ() - from.getZ()) > RADIUS) continue;
							long key = next.asLong();
							long cost = cur.cost() + moveCost(dy);
							if (cost >= best.getOrDefault(key, Long.MAX_VALUE)) continue;
							// 先判可走、再登记。旧写法先登记后判定:一个格子只要被第一个邻居试探失败就永久算到不了,
							// 别的方向进得去也不再试 —— 下落柱检查是"看从哪边进来"的规则,全靠这个顺序才成立。
							if (!walkableStep(level, pos, next)) continue;
							best.put(key, cost);
							open.add(new Open(next, cost, cur.steps() + 1));
						}
					}
				}
			}
			// 队列耗尽：退回备选（或彻底没有）
			result = fallback;
			done = true;
			stop = Stop.EXHAUSTED;
			return null;
		}
	}

	/** 走一步的代价(单位 0.2 步):走一步算 1 步,这一步每格高度差再加 {@link #HEIGHT_STEP_COST} 步。 */
	static long moveCost(int dy) {
		return 5L + 6L * Math.abs(dy);
	}


    interface Terrain {
        int maxY();
        boolean loaded(BlockPos pos);
        boolean standable(BlockPos pos);
        boolean blocked(BlockPos pos, boolean feet);
        java.util.List<net.minecraft.world.phys.AABB> collisions(BlockPos pos);
    }

    private record LevelTerrain(Level level) implements Terrain {
        public int maxY() { return level.getMaxY(); }
        public boolean loaded(BlockPos pos) { return level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4); }
        public boolean standable(BlockPos pos) { return loaded(pos) && standableGround(level.getBlockState(pos), level, pos); }
        public boolean blocked(BlockPos pos, boolean feet) { return !loaded(pos) || cellBlocked(level.getBlockState(pos), level, pos, feet); }
        public java.util.List<net.minecraft.world.phys.AABB> collisions(BlockPos pos) {
            var state = level.getBlockState(pos);
            if (state.is(Blocks.COBWEB)) return java.util.List.of(new net.minecraft.world.phys.AABB(0,0,0,1,1,1));
            return state.getCollisionShape(level, pos).toAabbs();
        }
    }

    public static boolean clearanceAtCurrent(Level level, BlockPos feet) {
        return level != null && clearanceAt(new LevelTerrain(level), feet);
    }

    static boolean clearanceAt(Terrain terrain, BlockPos feet) {
        Site site = inspectSite(terrain, feet);
        return site != null && site.clearanceOk;
    }

    private static Site inspectSite(Terrain terrain, BlockPos feet) {
        if (!terrain.standable(feet.below()) || terrain.blocked(feet, true)) return null;
        Site site = new Site();
        site.clearanceOk = hasOpenSky(terrain, feet, CLEARANCE);
        return site;
    }

    private static final class Site { boolean clearanceOk; }

    private static boolean hasOpenSky(Terrain terrain, BlockPos feet, int clearance) {
        int limit = Math.min(feet.getY() + clearance, terrain.maxY());
        // Player width + a 0.1 block safety margin on each side. A walkable low shape
        // above the player is still a ceiling; adjacent blocks can protrude into this box.
        var column = new net.minecraft.world.phys.AABB(feet.getX() + .1, feet.getY() + .6,
                feet.getZ() + .1, feet.getX() + .9, limit + 1d, feet.getZ() + .9);
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            BlockPos base = feet.offset(dx, 0, dz);
            if (!terrain.loaded(base)) return false;
            for (int y = feet.getY(); y <= limit; y++) {
                BlockPos pos = new BlockPos(base.getX(), y, base.getZ());
                for (var local : terrain.collisions(pos)) {
                    if (local.move(pos).intersects(column)) return false;
                }
            }
        }
        return true;
    }

	/**
	 * 可站立的地面:碰撞须占满整格 XZ 投影(整块/半砖/台阶/雪层/地毯/冰保留;
	 * 玻璃板/栅栏/铁链等细杆剔除——Baritone 站不稳也寻不过去)。空气/液体/蜘蛛网除外。
	 */
	private static boolean standableGround(BlockState st, Level level, BlockPos pos) {
		if (st.isAir() || st.liquid()) return false;
		if (st.is(Blocks.COBWEB)) return false;
		var shape = st.getCollisionShape(level, pos);
		if (shape.isEmpty()) return false;
		return fullFootprint(shape.bounds());
	}

	/** 碰撞是否占满整格 XZ 投影(纯 AABB 数学,可单测;半砖/台阶/雪层为 true,玻璃板/铁链为 false)。 */
	static boolean fullFootprint(net.minecraft.world.phys.AABB box) {
		double e = 1e-6;
		return box.minX <= e && box.maxX >= 1 - e && box.minZ <= e && box.maxZ >= 1 - e;
	}

	/** 形状顶部是否够矮(纯 AABB 数学,可单测;草/地毯/薄雪为 true,半砖以上为 false)。 */
	static boolean lowShape(net.minecraft.world.phys.AABB box, double maxTop) {
		return box.maxY <= maxTop + 1e-6;
	}

	/**
	 * 寻路格是否被挡(严格版,自家 Baritone 锁了破坏/放置的配套判据):
	 * 脚格允许可踏上之物(顶部≤0.6:半砖/台阶/雪层/地毯),头格只允许矮小可穿物(顶部≤0.25:
	 * 草/地毯/薄雪);玻璃板/栅栏/铁链等细杆两格都挡。蜘蛛网挡人。
	 */
	private static boolean cellBlocked(BlockState st, Level level, BlockPos pos, boolean feetCell) {
		if (st.isAir() || st.liquid()) return false;
		if (st.is(Blocks.COBWEB)) return true;
		if (st.isCollisionShapeFullBlock(level, pos)) return true;
		var shape = st.getCollisionShape(level, pos);
		if (shape.isEmpty()) return false;
		return !lowShape(shape.bounds(), feetCell ? 0.6 : 0.25);
	}

	/**
	 * 相邻两格走达判定:下一步的落点站得下、地面可站立、途中不撞头(严格版,细杆墙穿不过去)。
	 * 下落还要求一路掉得到落点(2026-12-20):落点头顶直到出发脚底的那一列必须无阻挡,
	 * 只看落点会把屋檐底下的格子算成可走。
	 */
	private static boolean walkableStep(Terrain level, BlockPos from, BlockPos to) {
		int dy = to.getY() - from.getY();
		if (dy > STEP_UP_MAX || dy < -DROP_MAX) return false;
		// 落点脚下必须可站立(占满投影,细杆不行)—— 先查这一条:下落的 20 个候选高度里绝大多数在半空,
		// 一次方块读取就排除,不必再去查整根下落柱
		if (!level.standable(to.below())) return false;
		// 落点身体两格可通行(脚格可踏上,头格须矮小可穿)
		BlockPos above = to.above();
		if (level.blocked(to, true)
				|| level.blocked(above, false)) return false;
		if (dy > 0) {
			// 爬升:头顶两格必须无阻挡(起跳高度;雪层/草可穿过,玻璃板/铁链不行)
			for (int y = from.getY() + 1; y <= to.getY() + 1; y++) {
				BlockPos pf = new BlockPos(from.getX(), y, from.getZ());
				BlockPos pt = new BlockPos(to.getX(), y, to.getZ());
				if (level.blocked(pf, false)
						&& level.blocked(pt, false)) return false;
			}
		} else if (dy < 0) {
			// 头格(to 头顶第一格)上面已经按头格标准查过,这里查它再往上、直到出发脚底的那一列
			for (int y = to.getY() + 2; y <= from.getY(); y++) {
				if (level.blocked(new BlockPos(to.getX(), y, to.getZ()), false)) return false;
			}
		}
		return true;
	}

}
