package cn.oleda.find.compat;

import net.minecraft.client.Minecraft;

/** Small adapter for the vanilla HUD visibility flag. */
public final class HudHide {
    private static final HudRecovery recovery = new HudRecovery();
    private HudHide() {
    }

    public static boolean get(Minecraft minecraft) {
        return minecraft != null && minecraft.options != null && minecraft.options.hideGui;
    }

    public static void set(Minecraft minecraft, boolean hidden) {
        if (minecraft != null && minecraft.options != null) {
            minecraft.options.hideGui = hidden || recovery.reconcile(false);
        }
    }

    /** Repeated screen init updates the same owner instead of nesting another mask. */
    public static void hold(Minecraft mc, Object owner, boolean hidden) {
        recovery.hold(owner, hidden);
        reconcile(mc);
    }

    public static void release(Minecraft mc, Object owner) {
        recovery.release(owner);
        reconcile(mc);
    }

    public static void holdPreserving(Minecraft mc, Object owner) {
        if (mc == null || mc.options == null) return;
        recovery.holdPreserving(owner, get(mc));
        reconcile(mc);
    }

    private static void reconcile(Minecraft mc) {
        if (mc != null && mc.options != null) set(mc, recovery.reconcile(get(mc)));
    }

    /** Repair delayed stale HUD writes for one second after returning to gameplay. */
    public static void tick(Minecraft mc) {
        if (mc != null && mc.options != null) set(mc, recovery.tick(get(mc)));
    }
}
