package cn.oleda.find;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

public final class FindKeyMappings {

    /** 实时扫描开关（默认 F4）：按一下开、再按一下关 —— **不是按住**。 */
    public static KeyMapping REALTIME_SCAN;
    /** 本地飞行中断键(默认右 Alt)。 */
    public static KeyMapping LOCAL_FLIGHT_ABORT;
    /** Manual riptide-firework assist toggle (default X). */
    public static KeyMapping RIPTIDE_FIREWORK;
    private FindKeyMappings() {}

    public static void register() {
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("oleda", "main"));
        REALTIME_SCAN = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.oleda.realtime_scan", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_F4, category));
        LOCAL_FLIGHT_ABORT = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.oleda.local_flight_abort", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_RALT, category));
        RIPTIDE_FIREWORK = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.oleda.riptide_firework", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_X, category));
    }
}
