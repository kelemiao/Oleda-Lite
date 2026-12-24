package cn.oleda.find.localflight;

import cn.oleda.find.config.SettingModes;

/** 装备判定的推进方式(纯计算,便于单测)。 */
public final class GearCheckMode {
    private GearCheckMode() {
    }

    /**
     * 这次本地飞行该用哪种推进。
     *
     * @param preference 玩家在「/xfind 设置 选择飞行模式」里选的档位:自动/三叉戟/烟花
     * @param qualifyingTrident 身上有合格的激流三叉戟(激流强化 + 经验修补 + 耐久 III + 耐久高于 5%)
     */
    public static String choose(int preference, boolean qualifyingTrident) {
        return switch (SettingModes.normalizeFlightMode(preference)) {
            case SettingModes.FLIGHT_FIREWORK -> "firework";
            case SettingModes.FLIGHT_TRIDENT -> "riptide";
            default -> qualifyingTrident ? "riptide" : "firework";
        };
    }
}
