package cn.oleda.find;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * Lite edition: plain vanilla text for the HUD and the takeoff mask.
 * The full edition routes these calls through Modern UI and its bundled fonts; here the
 * component is drawn with Minecraft's own font.
 */
public final class HudText {
    private HudText() {
    }

    public static void draw(GuiGraphics graphics, Font font, String value, int x, int y, int color, boolean shadow) {
        graphics.drawString(font, Component.literal(value), x, y, color, shadow);
    }

    public static int width(Font font, String value) {
        return font.width(value);
    }

    /** Text Oleda owns. Lite has no UI font, so the component is used as is. */
    public static Component component(Component value) {
        return value;
    }

    public static Component component(String value) {
        return Component.literal(value);
    }
}
