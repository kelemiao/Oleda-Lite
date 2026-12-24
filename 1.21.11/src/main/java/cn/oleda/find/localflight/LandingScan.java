package cn.oleda.find.localflight;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 指定 y 的降落点扫描（OBFS 移植，2026-09-21）。
 *
 * <p><b>OBFS = Olela Breadth-First Scan</b>：bot 端 elytra-pilot 的「反向可达扫描」——
 * 从目标反推「能正向走到目标」的落脚格。走路下落不对称（能落 ≤20、只能跳 +1），
 * 所以必须<b>反向</b>判定：种子 = 目标 reachRadius(3) 内的可站立格；对当前格 C 枚举
 * 相邻列前驱 P（P.y ∈ [C.y-1, C.y+DROP_MAX]），P 须可站立且能正向走到 C。
 * 本类逐条移植 bot 的 reachResolveStep / reachResolveDiagonal / obfsCellsThatCanReach /
 * landingCandidatesFromObfs 与落点安全判据，常量与 bot 一致。
 *
 * <p>客户端差异：未加载区块的方块读不到——按不可走/不净空处理（天然边界），
 * 与 bot 的 `blockAt → null` 语义对齐；时间预算 200ms（一次性计算，降落逼近前跑一次）。
 */
public final class LandingScan {

    /** OBFS 反向 BFS 水平半径（bot OBFS_RADIUS）。 */
    public static final int OBFS_RADIUS = 24;
    /** 反向 BFS 节点上限（bot OBFS_NODE_CAP）。 */
    public static final int OBFS_NODE_CAP = 60000;
    /** 反向 BFS 时间预算（bot OBFS_TIME_BUDGET_MS=180，客户端放宽到 200）。 */
    public static final long OBFS_TIME_BUDGET_MS = 200L;
    /** 落点扫描半径阶梯（bot LANDING_SCAN_RADII=[25,50,100]）。 */
    public static final int[] LANDING_SCAN_RADII = {25, 50, 100};
    /** 净空扫描上限（bot LANDING_SCAN_TOP_Y）。 */
    public static final int LANDING_SCAN_TOP_Y = 320;
    /** 落点最少开放边数（bot LANDING_MIN_OPEN_SIDES=2）。 */
    public static final int LANDING_MIN_OPEN_SIDES = 2;
    /** 单步下落上限（bot TAKEOFF_BFS_DROP_MAX=20）。 */
    public static final int DROP_MAX = 20;
    /** 单步爬升上限（bot TAKEOFF_BFS_STEP_UP=1）。 */
    public static final int STEP_UP = 1;
    /** 种子半径（bot：目标 ±3 立方）。 */
    public static final int SEED_RADIUS = 3;
    /** 「矮小可走」碰撞顶高上限（bot：雪层≤5层=0.625、半砖=0.5、地毯=0.0625）。 */
    private static final double LOW_WALK_MAX_TOP = 0.625 + 1e-6;
    /** 浮点容差。 */
    private static final double EPS = 1e-6;

    /** 扫描结果。 */
    public record Result(BlockPos spot, int radius, int reachCells, String note) {}

    private LandingScan() {
    }

    /**
     * 找「能走到目标」的最近可降落点（bot findLandingSpot 的 knowY 分支）。
     * 按半径阶梯 25/50/100 依次扫描，第一个出候选的半径即返回；
     * 全失败返回 null（调用方回退：目标柱顶面直降）。
     *
     * @param level 客户端世界（脚本主线程调用）
     * @param tx    目标 x（方块）
     * @param ty    目标 y（指定降落高度）
     * @param tz    目标 z（方块）
     */
    public static Result find(Level level, int tx, int ty, int tz) {
        for (int radius : LANDING_SCAN_RADII) {
            Set<Long> reach = obfsCellsThatCanReach(level, tx, ty, tz, radius);
            if (reach == null || reach.isEmpty()) {
                continue;
            }
            Candidate best = bestCandidate(level, reach, tx, ty, tz, radius);
            if (best != null) {
                return new Result(new BlockPos(best.x, best.y, best.z), radius, reach.size(), "obfs_selected");
            }
        }
        return null;
    }

    // ── 反向可达 BFS（bot obfsCellsThatCanReach 逐条对齐）──────────────────────

    /** @return 能正向走到目标的落脚格集合；目标附近无可站立格返回 null。 */
    static Set<Long> obfsCellsThatCanReach(Level level, int tx, int ty, int tz, int radius) {
        long deadline = System.nanoTime() + OBFS_TIME_BUDGET_MS * 1_000_000L;
        Set<Long> reachable = new HashSet<>();
        ArrayDeque<long[]> queue = new ArrayDeque<>();
        // 种子：目标 ±3 立方内的可站立格
        for (int dx = -SEED_RADIUS; dx <= SEED_RADIUS; dx++) {
            for (int dz = -SEED_RADIUS; dz <= SEED_RADIUS; dz++) {
                for (int dy = -SEED_RADIUS; dy <= SEED_RADIUS; dy++) {
                    int x = tx + dx, y = ty + dy, z = tz + dz;
                    if (isStandable(level, x, y, z) && reachable.add(BlockPos.asLong(x, y, z))) {
                        queue.add(new long[]{x, y, z});
                    }
                }
            }
        }
        if (queue.isEmpty()) {
            return null;
        }
        int expanded = 0;
        while (!queue.isEmpty()) {
            if (expanded++ > OBFS_NODE_CAP) break;
            // 时间预算检查每 16 个扩展一次（bot 是 64）——客户端主线程冻结预算更紧，
            // 每次扩展内部最多 8 方向 × 21 层候选，检查间隔越小超支越少。
            if ((expanded & 0xF) == 0 && System.nanoTime() > deadline) break;
            long[] cur = queue.poll();
            int cx = (int) cur[0], cy = (int) cur[1], cz = (int) cur[2];
            // 8 向（4 正交 + 4 对角）
            for (int dir = 0; dir < 8; dir++) {
                int dx = DIRS[dir][0], dz = DIRS[dir][1];
                int px = cx + dx, pz = cz + dz;
                if (Math.abs(px - tx) > radius || Math.abs(pz - tz) > radius) continue; // 方形窗口
                boolean diagonal = dx != 0 && dz != 0;
                // P.y ∈ [C.y-1, C.y+DROP_MAX]：上限是「从 P 落到 C」（反向），下限是「从 P 跳上 C」
                for (int py = cy + DROP_MAX; py >= cy - 1; py--) {
                    long key = BlockPos.asLong(px, py, pz);
                    if (reachable.contains(key)) continue;
                    if (!isStandable(level, px, py, pz)) continue;
                    int landing = diagonal
                            ? resolveDiagonal(level, px, py, pz, -dx, -dz) // P 朝 C 走
                            : resolveStep(level, px, py, pz, cx, cz);
                    if (landing == cy) {
                        reachable.add(key);
                        queue.add(new long[]{px, py, pz});
                    }
                }
            }
        }
        return reachable;
    }

    /** 8 向扩展方向（前 4 个正交、后 4 个对角，与 bot REACH_CARDINAL + REACH_DIAGONAL 同序）。 */
    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /**
     * 正向走一步：从 (x,y,z) 走进列 (nx,nz)，返回落脚 feet y；走不过去返回 {@link Integer#MIN_VALUE}。
     * （bot reachResolveStep）
     */
    static int resolveStep(Level level, int x, int y, int z, int nx, int nz) {
        int miss = Integer.MIN_VALUE;
        BlockPos atFeetPos = new BlockPos(nx, y, nz);
        if (!loaded(level, atFeetPos)) return miss;
        BlockState atFeet = level.getBlockState(atFeetPos);
        if (stepObstacle(level, atFeet, atFeetPos)) {
            // 脚下有整块：跳 +1（目标列与本列都要有身位）
            BlockPos up1 = new BlockPos(nx, y + 1, nz);
            BlockPos up2 = new BlockPos(nx, y + 2, nz);
            BlockPos mine2 = new BlockPos(x, y + 2, z);
            if (loaded(level, up1) && loaded(level, up2) && loaded(level, mine2)
                    && bodyClear(level, level.getBlockState(up1), up1)
                    && bodyClear(level, level.getBlockState(up2), up2)
                    && bodyClear(level, level.getBlockState(mine2), mine2)) {
                return y + STEP_UP;
            }
            return miss;
        }
        BlockPos above = new BlockPos(nx, y + 1, nz);
        if (!loaded(level, above)) return miss;
        if (!bodyClear(level, atFeet, atFeetPos) || !bodyClear(level, level.getBlockState(above), above)) {
            return miss;
        }
        BlockPos below = new BlockPos(nx, y - 1, nz);
        if (!loaded(level, below)) return miss;
        if (solidGround(level, level.getBlockState(below), below)) {
            return y; // 平走
        }
        // 下落 ≤ DROP_MAX：取最高的可站立支撑
        for (int fy = y - 1; fy >= y - DROP_MAX; fy--) {
            BlockPos fb = new BlockPos(nx, fy, nz);
            if (!loaded(level, fb)) return miss;
            BlockState st = level.getBlockState(fb);
            if (dangerous(st)) return miss;
            if (solidGround(level, st, fb)) {
                int feet = fy + 1;
                BlockPos f1 = new BlockPos(nx, feet, nz);
                BlockPos f2 = new BlockPos(nx, feet + 1, nz);
                if (loaded(level, f1) && loaded(level, f2)
                        && bodyClear(level, level.getBlockState(f1), f1)
                        && bodyClear(level, level.getBlockState(f2), f2)) {
                    return feet;
                }
                return miss;
            }
        }
        return miss;
    }

    /** 对角一步：目标列可达 + 两条正交「挤压列」在身位层可通行（bot reachResolveDiagonal）。 */
    static int resolveDiagonal(Level level, int x, int y, int z, int dx, int dz) {
        int ny = resolveStep(level, x, y, z, x + dx, z + dz);
        if (ny == Integer.MIN_VALUE) return ny;
        int[] layers = ny == y + 1 ? new int[]{0, 1, 2} : new int[]{0, 1};
        for (int ly : layers) {
            BlockPos a = new BlockPos(x, y + ly, z + dz);
            BlockPos b = new BlockPos(x + dx, y + ly, z);
            if (!loaded(level, a) || !loaded(level, b)) return Integer.MIN_VALUE;
            if (!bodyClear(level, level.getBlockState(a), a) || !bodyClear(level, level.getBlockState(b), b)) {
                return Integer.MIN_VALUE;
            }
        }
        return ny;
    }

    // ── 落点候选与安全（bot landingCandidatesFromObfs + getLandingSafety）────────

    private static final class Candidate {
        int x, y, z;
        double offset, dyAbs;
    }

    /** 反向可达集 → 可降落候选（净空 + 落点安全过滤）→ 排序取最优。 */
    private static Candidate bestCandidate(Level level, Set<Long> reach, int cx, int cy, int cz, int radius) {
        Candidate best = null;
        for (long key : reach) {
            int x = BlockPos.getX(key), y = BlockPos.getY(key), z = BlockPos.getZ(key);
            if (Math.abs(x - cx) > radius || Math.abs(z - cz) > radius) continue;
            BlockPos groundPos = new BlockPos(x, y - 1, z);
            if (!loaded(level, groundPos)) continue;
            BlockState ground = level.getBlockState(groundPos);
            if (!landingOpenSkySafe(level, x, y, z)) continue;
            if (!landingSafe(level, x, y, z, ground)) continue;
            Candidate c = new Candidate();
            c.x = x;
            c.y = y;
            c.z = z;
            c.offset = Math.hypot(x - cx, z - cz);
            c.dyAbs = Math.abs(y - cy);
            if (best == null || better(c, best)) {
                best = c;
            }
        }
        return best;
    }

    /** 排序：y 差桶(<3/<8/<16/其余) → 水平偏移 → |dy|（bot 同款）。 */
    private static boolean better(Candidate a, Candidate b) {
        int ba = yBucket(a.dyAbs), bb = yBucket(b.dyAbs);
        if (ba != bb) return ba < bb;
        if (a.offset != b.offset) return a.offset < b.offset;
        return a.dyAbs < b.dyAbs;
    }

    private static int yBucket(double dyAbs) {
        if (dyAbs < 3) return 0;
        if (dyAbs < 8) return 1;
        if (dyAbs < 16) return 2;
        return 3;
    }

    /** 落点安全（bot getLandingSafety）：身位 3 格净空、地面非树叶/雪/危险方块、≥2 面开放。 */
    static boolean landingSafe(Level level, int x, int y, int z, BlockState ground) {
        for (int dy = 0; dy <= 2; dy++) {
            BlockPos p = new BlockPos(x, y + dy, z);
            if (!loaded(level, p)) return false;
            BlockState st = level.getBlockState(p);
            if (dangerous(st)) return false;
            if (!collisionEmpty(level, st, p)) return false;
        }
        if (ground.getBlock() instanceof LeavesBlock) return false;
        if (ground.is(Blocks.SNOW) || ground.is(Blocks.POWDER_SNOW)) return false;
        if (dangerous(ground)) return false;
        return countOpenSides(level, x, y, z) >= LANDING_MIN_OPEN_SIDES;
    }

    /** 头顶全开（bot getLandingOpenSkySafety）：从落点向上到 y=320 无遮挡、无危险块。 */
    static boolean landingOpenSkySafe(Level level, int x, int y, int z) {
        int top = Math.min(LANDING_SCAN_TOP_Y, level.getMaxY());
        for (int yy = y; yy <= top; yy++) {
            BlockPos p = new BlockPos(x, yy, z);
            if (!loaded(level, p)) return false;
            BlockState st = level.getBlockState(p);
            if (dangerous(st)) return false;
            if (!collisionEmpty(level, st, p)) return false;
        }
        return true;
    }

    /** 四面（4 正交 × 3 层）全空的边数；危险方块（水/岩浆/火）不算「开」（bot 同判据）。 */
    private static int countOpenSides(Level level, int x, int y, int z) {
        int open = 0;
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            boolean ok = true;
            for (int dy = 0; dy <= 2 && ok; dy++) {
                BlockPos p = new BlockPos(x + d[0], y + dy, z + d[1]);
                if (!loaded(level, p)) {
                    ok = false;
                    break;
                }
                BlockState st = level.getBlockState(p);
                if (dangerous(st) || !collisionEmpty(level, st, p)) {
                    ok = false;
                }
            }
            if (ok) open++;
        }
        return open;
    }

    // ── 方块语义（bot reach* 谓词的 Java 映射）────────────────────────────────

    /** 区块已加载？未加载一律按「不可用」处理（与 bot blockAt→null 对齐）。 */
    private static boolean loaded(Level level, BlockPos pos) {
        return level.hasChunkAt(pos);
    }

    /** 可站立：正下方是可站立地面 + 身位两格可通行（bot reachIsStandable）。 */
    static boolean isStandable(Level level, int x, int y, int z) {
        BlockPos below = new BlockPos(x, y - 1, z);
        if (!loaded(level, below)) return false;
        if (!solidGround(level, level.getBlockState(below), below)) return false;
        BlockPos f = new BlockPos(x, y, z);
        BlockPos h = new BlockPos(x, y + 1, z);
        return loaded(level, f) && loaded(level, h)
                && bodyClear(level, level.getBlockState(f), f)
                && bodyClear(level, level.getBlockState(h), h);
    }

    /**
     * 可站立地面：碰撞占满整格 XZ 投影（整块/半砖/台阶/雪层/地毯/冰保留；
     * 玻璃板/栅栏/铁链等细杆剔除——与 TakeoffScan 同判据，实测教训见其类注释）。
     * 危险方块（岩浆/火/仙人掌/水…）先拒——bot 的 reachIsSolid/reachLowWalkable 处处先过
     * isDangerousLandingBlock，不能让岩浆块地台变成可站立面（评审 2026-09-21）。
     */
    static boolean solidGround(Level level, BlockState st, BlockPos pos) {
        if (st.isAir() || st.liquid()) return false;
        if (st.is(Blocks.COBWEB)) return false;
        if (dangerous(st)) return false;
        var shape = st.getCollisionShape(level, pos);
        if (shape.isEmpty()) return false;
        return fullFootprint(shape.bounds());
    }

    /** 碰撞是否占满整格 XZ 投影（与 TakeoffScan.fullFootprint 同式）。 */
    static boolean fullFootprint(AABB box) {
        return box.minX <= EPS && box.maxX >= 1 - EPS && box.minZ <= EPS && box.maxZ >= 1 - EPS;
    }

    /**
     * 身位可通行（bot reachBodyClear）：空气/无碰撞/门类可开/矮小可走。
     * 危险方块（水/岩浆/火…）一律不可走——对齐 bot 的 isDangerousLandingBlock 前置否决；
     * 铁门不算可开（bot isOpenable 显式排除 iron_*，Baritone 的 MovementHelper 也拒绝，
     * 且本 mod 关了 allowBreak 挖不开——评审 2026-09-21）。
     */
    static boolean bodyClear(Level level, BlockState st, BlockPos pos) {
        if (st.isAir()) return true;
        if (dangerous(st)) return false;
        if (st.liquid()) return false;
        if (st.is(Blocks.COBWEB)) return false;
        if ((st.getBlock() instanceof DoorBlock || st.getBlock() instanceof FenceGateBlock)
                && !st.is(Blocks.IRON_DOOR)) {
            return true;
        }
        return lowWalkable(level, st, pos);
    }

    /** 脚下有整块（bot reachStepObstacle）：整格碰撞 / 双层半砖 / 高雪层。 */
    static boolean stepObstacle(Level level, BlockState st, BlockPos pos) {
        return st.isCollisionShapeFullBlock(level, pos);
    }

    /** 矮小可走（顶 ≤0.625：半砖/台阶/雪层≤5/地毯——bot reachLowWalkable 的映射）。 */
    static boolean lowWalkable(Level level, BlockState st, BlockPos pos) {
        var shape = st.getCollisionShape(level, pos);
        if (shape.isEmpty()) return true;
        return shape.bounds().maxY <= LOW_WALK_MAX_TOP;
    }

    /** 碰撞为空（落点净空判据）。 */
    private static boolean collisionEmpty(Level level, BlockState st, BlockPos pos) {
        return st.getCollisionShape(level, pos).isEmpty();
    }

    /** 危险方块（bot isDangerousLandingBlock 的 Java 版）。 */
    static boolean dangerous(BlockState st) {
        return st.is(Blocks.LAVA) || st.is(Blocks.FIRE) || st.is(Blocks.SOUL_FIRE)
                || st.is(Blocks.CAMPFIRE) || st.is(Blocks.SOUL_CAMPFIRE)
                || st.is(Blocks.MAGMA_BLOCK) || st.is(Blocks.CACTUS)
                || st.is(Blocks.SWEET_BERRY_BUSH)
                || st.is(Blocks.WATER) || st.is(Blocks.BUBBLE_COLUMN)
                || st.is(Blocks.KELP) || st.is(Blocks.KELP_PLANT)
                || st.is(Blocks.SEAGRASS) || st.is(Blocks.TALL_SEAGRASS);
    }

    /** 玩家脚底位置（调试/日志用）。 */
    static Vec3 center(BlockPos p) {
        return new Vec3(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
    }
}
