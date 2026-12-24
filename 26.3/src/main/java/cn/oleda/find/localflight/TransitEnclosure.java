package cn.oleda.find.localflight;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.function.Function;

/** Optimistic connectivity: only a continuous shell of loaded solid cubes proves enclosure. */
public final class TransitEnclosure {
    public enum Cell { OPEN, SOLID, UNKNOWN }
    public enum Result { PENDING, ENCLOSED, INCONCLUSIVE }

    private static final Direction[] SIDES = Direction.values();
    private final BlockPos origin;
    private final int limit;
    private final int radius;
    private final ArrayDeque<BlockPos> open = new ArrayDeque<>();
    private final HashSet<Long> seen = new HashSet<>();
    private boolean started;
    private Result result = Result.PENDING;

    public TransitEnclosure(BlockPos origin, int limit, int radius) {
        this.origin = origin.immutable();
        this.limit = limit;
        this.radius = radius;
    }

    public Result step(Level level, long deadline) {
        return step(p -> {
            if (p.getY() < level.getMinY() || p.getY() > level.getMaxY()
                    || !level.hasChunk(p.getX() >> 4, p.getZ() >> 4)) return Cell.UNKNOWN;
            var state = level.getBlockState(p);
            // Treat even partial openings, fluids and interactive passages as potentially traversable.
            return state.isCollisionShapeFullBlock(level, p) && state.isSolidRender()
                    ? Cell.SOLID : Cell.OPEN;
        }, deadline);
    }

    public Result step(Function<BlockPos, Cell> terrain, long deadline) {
        if (result != Result.PENDING) return result;
        if (!started) {
            started = true;
            if (terrain.apply(origin) != Cell.OPEN || terrain.apply(origin.above()) != Cell.OPEN) {
                return result = Result.INCONCLUSIVE;
            }
            open.add(origin);
            seen.add(origin.asLong());
        }
        while (!open.isEmpty()) {
            if (System.currentTimeMillis() >= deadline) return Result.PENDING;
            BlockPos current = open.remove();
            for (Direction side : SIDES) {
                BlockPos neighbour = current.relative(side);
                if (!seen.add(neighbour.asLong())) continue;
                Cell cell = terrain.apply(neighbour);
                if (cell == Cell.SOLID) continue;
                if (cell == Cell.UNKNOWN || seen.size() >= limit
                        || Math.abs(neighbour.getX() - origin.getX()) >= radius
                        || Math.abs(neighbour.getY() - origin.getY()) >= radius
                        || Math.abs(neighbour.getZ() - origin.getZ()) >= radius) {
                    return result = Result.INCONCLUSIVE;
                }
                open.add(neighbour);
            }
        }
        return result = Result.ENCLOSED;
    }
}
