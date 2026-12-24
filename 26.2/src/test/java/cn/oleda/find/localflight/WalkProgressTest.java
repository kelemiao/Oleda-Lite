package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * 2026-12-20 主人:「另外给降落后的寻路收尾也加入这个进度显示」—— 落地后步行段的进度怎么算。
 */
class WalkProgressTest {
    @Test
    void progressIsHowMuchOfTheStartDistanceIsWalked() {
        assertEquals(0.0, WalkProgress.fraction(10.0, 10.0), 1e-9, "刚出发:空的");
        assertEquals(0.25, WalkProgress.fraction(7.5, 10.0), 1e-9);
        assertEquals(0.5, WalkProgress.fraction(5.0, 10.0), 1e-9);
        assertEquals(1.0, WalkProgress.fraction(0.0, 10.0), 1e-9, "到了:满格");
    }

    @Test
    void theReadingNeverLeavesTheZeroToOneRange() {
        // 绕路时离目标反而比出发时更远:进度停在 0,不出负数;越过目标 / 落点比出发时记的更近:停在 1。
        assertEquals(0.0, WalkProgress.fraction(14.0, 10.0), 1e-9);
        assertEquals(0.0, WalkProgress.fraction(Double.POSITIVE_INFINITY, 10.0), 1e-9);
        assertEquals(1.0, WalkProgress.fraction(-1.0, 10.0), 1e-9);
    }

    @Test
    void badNumbersReadAsAnEmptyBar() {
        assertEquals(0.0, WalkProgress.fraction(5.0, 0.0), 1e-9, "没记到出发距离");
        assertEquals(0.0, WalkProgress.fraction(5.0, -3.0), 1e-9);
        assertEquals(0.0, WalkProgress.fraction(5.0, Double.NaN), 1e-9);
        assertEquals(0.0, WalkProgress.fraction(5.0, Double.POSITIVE_INFINITY), 1e-9);
        assertEquals(0.0, WalkProgress.fraction(Double.NaN, 10.0), 1e-9, "剩余距离读不出来:宁可不动");
    }

    @Test
    void theStartDistanceIsAtLeastOneBlockAndNeverInvalid() {
        assertEquals(10.0, WalkProgress.start(10.0), 1e-9);
        assertEquals(1.0, WalkProgress.start(0.4), 1e-9, "不足 1 格按 1 格:否则走半格就是 100%");
        assertEquals(1.0, WalkProgress.start(0.0), 1e-9);
        assertEquals(1.0, WalkProgress.start(-2.0), 1e-9);
        assertEquals(1.0, WalkProgress.start(Double.NaN), 1e-9);
        assertEquals(1.0, WalkProgress.start(Double.POSITIVE_INFINITY), 1e-9);
    }
}
