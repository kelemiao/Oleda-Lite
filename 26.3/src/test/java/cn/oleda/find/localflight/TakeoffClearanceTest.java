package cn.oleda.find.localflight;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TakeoffClearanceTest {
    private static class Flat implements TakeoffScan.Terrain {
        public int maxY() { return 80; }
        public boolean loaded(BlockPos p) { return true; }
        public boolean standable(BlockPos p) { return p.getY() == -1; }
        public boolean blocked(BlockPos p, boolean feet) { return false; }
        public List<AABB> collisions(BlockPos p) { return List.of(); }
    }

    @Test void thinCeilingIsAnAscentObstacleEvenThoughItIsWalkable() {
        var terrain = new Flat() {
            public List<AABB> collisions(BlockPos p) {
                return p.getX() == 0 && p.getZ() == 0 && p.getY() == 40
                        ? List.of(new AABB(0, 0, 0, 1, .125, 1)) : List.of();
            }
        };
        assertFalse(TakeoffScan.clearanceAt(terrain, BlockPos.ZERO));
    }

    @Test void adjacentProtrudingCollisionIsIncludedInThePlayerCorridor() {
        var terrain = new Flat() {
            public List<AABB> collisions(BlockPos p) {
                return p.equals(new BlockPos(1, 40, 0))
                        ? List.of(new AABB(-.2, 0, 0, 1, 1, 1)) : List.of();
            }
        };
        assertFalse(TakeoffScan.clearanceAt(terrain, BlockPos.ZERO));
    }

    @Test void unknownTerrainNeverBecomesAnOpenSkyTakeoffSpot() {
        var terrain = new Flat() { public boolean loaded(BlockPos p) { return false; } };
        assertFalse(TakeoffScan.clearanceAt(terrain, BlockPos.ZERO));
    }

    @Test void openSkyRemainsValid() {
        assertTrue(TakeoffScan.clearanceAt(new Flat(), BlockPos.ZERO));
    }

    @Test void ceilingOnHighestLegalWorldLayerIsIncluded() {
        var terrain = new Flat() {
            public List<AABB> collisions(BlockPos p) {
                return p.equals(new BlockPos(0, maxY(), 0))
                        ? List.of(new AABB(0, 0, 0, 1, .125, 1)) : List.of();
            }
        };
        assertFalse(TakeoffScan.clearanceAt(terrain, BlockPos.ZERO));
    }

    @Test void exhaustedNodeBudgetFinishesInsteadOfReturningPendingForever() {
        var session = new TakeoffScan.Session(BlockPos.ZERO);
        var terrain = new Flat() {
            public boolean standable(BlockPos p) { return true; }
            public List<AABB> collisions(BlockPos p) { return List.of(new AABB(0, 0, 0, 1, 1, 1)); }
        };
        for (int i = 0; i < 10 && !session.done; i++) session.stepTerrain(terrain, System.currentTimeMillis() + 5000);
        assertTrue(session.done, "达到节点上限必须结束扫描，不能在下一帧永久重复 return");
    }
}
