package cn.oleda.find.compat;

import net.minecraft.client.Minecraft;

/**
 * HUD visibility bridge for 26.2. The old {@code options.hideGui} setting was
 * removed; the mapped {@link net.minecraft.client.gui.Hud} API is the source
 * of truth now.
 */
public final class HudHide {
    private static final HudRecovery recovery = new HudRecovery();
    private HudHide() {}

    public static boolean get(Minecraft mc) {
        return mc != null && mc.gui != null && mc.gui.hud != null && mc.gui.hud.isHidden();
    }

    public static void set(Minecraft mc, boolean hidden) {
        if (mc == null || mc.gui == null || mc.gui.hud == null) return;
        ((cn.oleda.find.mixin.HudVisibilityAccess) mc.gui.hud).oleda$setHidden(hidden || recovery.reconcile(false));
    }

    public static void hold(Minecraft mc, Object owner, boolean hidden) {
        recovery.hold(owner, hidden);
        reconcile(mc);
    }

    public static void release(Minecraft mc, Object owner) {
        recovery.release(owner);
        reconcile(mc);
    }

    public static void holdPreserving(Minecraft mc, Object owner) {
        if (!available(mc)) return;
        recovery.holdPreserving(owner, get(mc));
        reconcile(mc);
    }

    private static boolean available(Minecraft mc) {
        return mc != null && mc.gui != null && mc.gui.hud != null;
    }

    private static void reconcile(Minecraft mc) {
        if (available(mc)) set(mc, recovery.reconcile(get(mc)));
    }

    public static void tick(Minecraft mc) {
        if (available(mc)) set(mc, recovery.tick(get(mc)));
    }
}
