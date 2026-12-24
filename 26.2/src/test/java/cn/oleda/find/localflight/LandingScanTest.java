package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * OBFS 降落扫描的纯逻辑判据（不依赖图形环境/世界）：
 * 可站立地面的「占满整格 XZ 投影」数学（与 TakeoffScan.fullFootprint 同式），
 * 以及常量与 bot elytra-pilot 的对齐（防搬运时改错数）。
 */
class LandingScanTest {

    @Test
    @DisplayName("fullFootprint：整块/半砖/雪层为真，细杆（玻璃板/栅栏）为假")
    void fullFootprintMatches() {
        // 整块
        assertTrue(LandingScan.fullFootprint(new AABB(0, 0, 0, 1, 1, 1)));
        // 半砖（下半）
        assertTrue(LandingScan.fullFootprint(new AABB(0, 0, 0, 1, 0.5, 1)));
        // 雪层（薄）
        assertTrue(LandingScan.fullFootprint(new AABB(0, 0, 0, 1, 0.125, 1)));
        // 玻璃板（XZ 只占中间一条）
        assertFalse(LandingScan.fullFootprint(new AABB(0.4375, 0, 0, 0.5625, 1, 1)));
        // 栅栏（中心柱）
        assertFalse(LandingScan.fullFootprint(new AABB(0.375, 0, 0.375, 0.625, 1.5, 0.625)));
        // 边缘贴合（浮点容差内）
        assertTrue(LandingScan.fullFootprint(new AABB(1e-7, 0, 1e-7, 1 - 1e-7, 1, 1 - 1e-7)));
    }

    @Test
    @DisplayName("常量与 bot elytra-pilot 对齐（OBFS 半径/节点上限/落差/半径阶梯/净空上限）")
    void constantsMatchBot() {
        assertEquals(24, LandingScan.OBFS_RADIUS);
        assertEquals(60000, LandingScan.OBFS_NODE_CAP);
        assertEquals(20, LandingScan.DROP_MAX);
        assertEquals(1, LandingScan.STEP_UP);
        assertEquals(3, LandingScan.SEED_RADIUS);
        assertEquals(2, LandingScan.LANDING_MIN_OPEN_SIDES);
        assertEquals(320, LandingScan.LANDING_SCAN_TOP_Y);
        assertEquals(3, LandingScan.LANDING_SCAN_RADII.length);
        assertEquals(25, LandingScan.LANDING_SCAN_RADII[0]);
        assertEquals(50, LandingScan.LANDING_SCAN_RADII[1]);
        assertEquals(100, LandingScan.LANDING_SCAN_RADII[2]);
    }
}
