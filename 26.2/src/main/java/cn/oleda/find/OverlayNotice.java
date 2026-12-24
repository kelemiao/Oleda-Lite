package cn.oleda.find;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Lite edition: the vanilla overlay message (the line above the hotbar) replaces the
 * top-right popup cards. It is the same channel Tweakeroo uses for its toggle messages.
 * The bar does not wrap, so every message here must stay short.
 * (26.x: {@code LocalPlayer.sendOverlayMessage}; 1.21.11 used {@code displayClientMessage(text, true)}.)
 */
public final class OverlayNotice {
    private OverlayNotice() {
    }

    /** Shows one line above the hotbar for a few seconds; ignored while no player is in a world. */
    public static void actionBar(String text) {
        actionBar(Minecraft.getInstance(), text);
    }

    public static void actionBar(Minecraft mc, String text) {
        if (mc == null || mc.player == null || text == null || text.isBlank()) return;
        mc.player.sendOverlayMessage(Component.literal(text));
    }

    /** A titled notice on one line: "title · body" (the body is dropped when empty). */
    public static void text(String title, String body) {
        if (title == null || title.isBlank()) return;
        actionBar(body == null || body.isBlank() ? title : title + " · " + body);
    }

    /** Same line, prefixed so it reads as coming from Oleda. */
    public static void warning(String title, String body) {
        text("§e[欧乐达] " + title, body);
    }
}
