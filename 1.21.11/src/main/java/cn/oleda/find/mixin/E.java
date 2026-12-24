package cn.oleda.find.mixin;

import cn.oleda.find.FastArrivalClient;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Xaero 右键菜单“传送到这里”选项的匿名内部类（GuiMap$6）。
 *
 * <p>即使菜单项出现，原版在点击确认时还有第二道防御检查
 * （生存且未探索仍拒绝调用 MapTeleporter.teleport）。本 Mixin 在快速到达开启时
 * 把该检查内的 canHurtPlayer() 同样视同 false，让黑区点击真正走到
 * MapTeleporter.teleport，随后由 I 转快速到达。</p>
 */
@Mixin(targets = "xaero.map.gui.GuiMap$6")
public final class E {

    @Redirect(require = 0, method = "onAction",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;canHurtPlayer()Z"))
    private static boolean oleda$treatAsCreative(MultiPlayerGameMode gameMode) {
        if (FastArrivalClient.canBypassTeleportSurvivalGate()) {
            return false;
        }
        return gameMode.canHurtPlayer();
    }
}