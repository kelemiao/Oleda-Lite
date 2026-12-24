package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;

import cn.oleda.find.config.SettingModes;
import org.junit.jupiter.api.Test;

/** 2026-12-23「选择飞行模式」:自动=三叉戟优先否则烟花,三叉戟=强制激流,烟花=强制烟花。 */
class GearCheckModeTest {
    @Test
    void automaticPrefersATridentAndOtherwiseFallsBackToFireworks() {
        assertEquals("riptide", GearCheckMode.choose(SettingModes.FLIGHT_AUTO, true), "有好三叉戟就激流");
        assertEquals("firework", GearCheckMode.choose(SettingModes.FLIGHT_AUTO, false), "没有好三叉戟退回烟花");
    }

    @Test
    void tridentModeForcesRiptide() {
        assertEquals("riptide", GearCheckMode.choose(SettingModes.FLIGHT_TRIDENT, true));
        assertEquals("riptide", GearCheckMode.choose(SettingModes.FLIGHT_TRIDENT, false),
                "三叉戟档缺三叉戟由 check 判不通过,不在选择阶段退回烟花");
    }

    @Test
    void fireworkModeForcesFireworksEvenWithAGoodTrident() {
        assertEquals("firework", GearCheckMode.choose(SettingModes.FLIGHT_FIREWORK, true));
        assertEquals("firework", GearCheckMode.choose(SettingModes.FLIGHT_FIREWORK, false));
    }

    @Test
    void unknownPreferencesFallBackToAutomatic() {
        assertEquals("riptide", GearCheckMode.choose(99, true));
        assertEquals("firework", GearCheckMode.choose(-1, false));
    }
}
