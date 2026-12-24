package cn.oleda.find.mixin;

import cn.oleda.find.FastArrivalClient;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Xaero World Map 右键菜单构建处（GuiMap#getRightClickOptions）。
 *
 * <p>原版逻辑：生存模式下只有当点击位置已探索（有高度）时才出现“传送到这里”菜单项；
 * 未探索区域（黑区）只显示“不能传送到这里”。本 Mixin 在快速到达开启时把
 * canHurtPlayer() 视同 false（即“视同创造模式”），使黑区也出现传送菜单项；
 * 点击后由 I 拦截并转快速到达。开关关闭时完全保持原版行为。</p>
 */
@Mixin(targets = "xaero.map.gui.GuiMap")
public final class F {

    @Redirect(require = 0, method = "getRightClickOptions",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;canHurtPlayer()Z"))
    private static boolean oleda$treatAsCreative(MultiPlayerGameMode gameMode) {
        if (FastArrivalClient.canBypassTeleportSurvivalGate()) {
            return false;
        }
        return gameMode.canHurtPlayer();
    }
}