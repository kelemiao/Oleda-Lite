package cn.oleda.find.mixin;

import cn.oleda.find.FastArrivalClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xaero.map.world.MapWorld;

/** Intercepts Xaero's map action before its unsurveyed-region guard returns. */
@Mixin(targets = "xaero.map.teleport.MapTeleporter")
public final class I {
    @Inject(require = 0, method = "teleport", at = @At("HEAD"), cancellable = true)
    private void oleda$intercept(Screen screen, MapWorld mapWorld, int x, int y, int z,
                                     ResourceKey<Level> dimension, CallbackInfo ci) {
        String dim = dimension == null ? null : dimension.identifier().toString();
        if (FastArrivalClient.interceptXaeroTeleport(x, z, dim)) {
            // 原版 teleport 第一件事就是关闭地图界面；拦截成功时模拟相同行为，避免地图残留。
            // ⚠ 但只有当前 screen **仍是这张地图** 时才关：本地飞行在下单那一刻就已经把黑色遮罩
            // 设成了当前 screen，无条件 setScreen(null) 会把遮罩一起关掉 —— 玩家于是能看见自己
            // 怎么飞的（2026-09-26 用户实测：Xaero 地图点传送后遮罩全程没出现）。
            Minecraft mc = Minecraft.getInstance();
            if (mc.gui.screen() == screen) {
                mc.gui.setScreen(null);
            }
            ci.cancel();
        }
    }
}
