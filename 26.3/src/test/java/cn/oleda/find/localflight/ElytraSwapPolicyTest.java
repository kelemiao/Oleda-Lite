package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 换翅策略的常数关系（2026-09-23 用户口径：mod 要有「自动替换鞘翅」+「低于 5% 自动停止飞行降落」两层）。
 *
 * <p>ElytraSwap 本体吃 LocalPlayer 不好单测，但它的触发阈值与 GearCheck 的硬红线之间的关系
 * 是可以锁死的 —— 两层保护一旦互相短路（比如换装线掉到 5% 以下），用户要的行为就没了。
 */
class ElytraSwapPolicyTest {

    @Test
    @DisplayName("换装线(15%)必须严格高于 5% 硬线 —— 先换翅、无备件才停飞降落")
    void swapThresholdAboveHardLine() {
        assertTrue(ElytraSwap.SWAP_PCT > GearCheck.ELYTRA_DURABILITY_MIN_PCT,
                "换装触发线必须高于 5% 硬线,否则 5% 先触发、永远轮不到换翅");
    }

    @Test
    @DisplayName("备件线(10%)也必须高于 5% 硬线 —— 换上一把快坏的翅没有意义")
    void spareThresholdAboveHardLine() {
        assertTrue(ElytraSwap.SPARE_MIN_PCT > GearCheck.ELYTRA_DURABILITY_MIN_PCT,
                "备件最低耐久必须高于 5% 硬线,否则换完立刻又触发应急");
        assertTrue(ElytraSwap.SPARE_MIN_PCT < ElytraSwap.SWAP_PCT,
                "备件线应低于换装线(换装线是『当前翅不行了』,备件线是『备件要比它强』)");
    }

    @Test
    @DisplayName("换装线不能太激进(>30% 会频繁换翅)也不能太保守(<5% 失去意义)")
    void swapThresholdSane() {
        assertTrue(ElytraSwap.SWAP_PCT <= 0.30, "换装线过高会频繁换翅,影响飞行");
        assertTrue(ElytraSwap.MIN_GROUND_CLEARANCE >= 20.0, "低空换翅会掉高,净空门不能太小");
    }
}
