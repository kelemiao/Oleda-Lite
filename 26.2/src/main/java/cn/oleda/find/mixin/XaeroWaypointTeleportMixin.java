package cn.oleda.find.mixin;

import cn.oleda.find.FastArrivalClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xaero.common.minimap.waypoints.Waypoint;
import xaero.hud.minimap.BuiltInHudModules;
import xaero.hud.minimap.world.MinimapWorld;

/** The U-screen uses its own teleporter and can bypass the generic command event. */
@Mixin(targets = "xaero.hud.minimap.waypoint.WaypointTeleport")
public abstract class XaeroWaypointTeleportMixin {
    @Inject(method = "teleportToWaypoint(Lxaero/common/minimap/waypoints/Waypoint;Lxaero/hud/minimap/world/MinimapWorld;Lnet/minecraft/client/gui/screens/Screen;Z)V",
            at = @At("HEAD"), cancellable = true)
    private void oleda$teleport(Waypoint waypoint, MinimapWorld world, Screen screen, boolean respectHidden,
                                CallbackInfo ci) {
        var session = BuiltInHudModules.MINIMAP.getCurrentSession();
        var current = session == null ? null : session.getWorldManager().getCurrentWorld();
        // Never turn a waypoint from a different saved server into a flight in this server.
        if (waypoint == null || world == null || current == null || world.getDimId() == null
                || !world.getContainer().getRoot().getPath().equals(current.getContainer().getRoot().getPath())) return;
        if (FastArrivalClient.interceptMapTeleport("xaero", waypoint.getX(), waypoint.getZ(),
                world.getDimId().identifier().toString(), waypoint.isYIncluded() ? (double) waypoint.getY() : null)) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.gui.screen() == screen) mc.gui.setScreen(null);
            ci.cancel();
        }
    }
}
