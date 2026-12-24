package cn.oleda.find.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.MouseHandler;

/**
 * 滚轮的**主手锁定**拦截（快捷面板退役后本类只剩这一路，2026-10-15）。
 *
 * <p>飞行中主手锁定(用户口径 2026-09-26)：滚轮不许换快捷栏。
 * ⚠ 只在**没有界面**时拦 —— 滚轮在没有 Screen 时才会落到原版换快捷栏那条路；
 * 带界面的滚轮是列表/滑块要用的（ESC → 暂停菜单 → 设置里的滑块就靠它）。
 */
@Mixin(MouseHandler.class)
public final class K {

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void oleda$mainHandLock(long window, double xOffset, double yOffset, CallbackInfo ci) {
        if (cn.oleda.find.localflight.LocalFlightManager.mainHandLocked()
                && net.minecraft.client.Minecraft.getInstance().screen == null) {
            ci.cancel();
        }
    }
}
