package cn.oleda.find;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

public final class FindKeyMappings {

    /** 实时扫描开关（默认 F4）：按一下开、再按一下关 —— **不是按住**。 */
    public static KeyMapping REALTIME_SCAN;
    /** 本地飞行中断键(默认右 Alt)。 */
    public static KeyMapping LOCAL_FLIGHT_ABORT;
    /** 手动激流烟花辅助开关（默认 X）。 */
    public static KeyMapping RIPTIDE_FIREWORK;
    private FindKeyMappings() {}

    public static void register() {
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("oleda", "main"));
        REALTIME_SCAN = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.oleda.realtime_scan", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_F4, category));
        LOCAL_FLIGHT_ABORT = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.oleda.local_flight_abort", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_RIGHT_ALT, category));
        RIPTIDE_FIREWORK = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.oleda.riptide_firework", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_X, category));
    }
}
