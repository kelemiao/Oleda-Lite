package cn.oleda.find.mixin;

import cn.oleda.find.localflight.RiptideFireworkController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Punchy routes first-person item animation through this config check before
 * its trident state machine runs. Treat only Oleda's mode-owned main-hand
 * trident as vanilla so the server-side charge remains unchanged.
 */
@Pseudo
@Mixin(targets = "punchy.config.PunchyConfig", remap = false)
public abstract class RiptidePunchyHandMixin {
    @Inject(method = "isHandBlacklisted", at = @At("HEAD"),
            cancellable = true, remap = false)
    private static void oleda$leaveModeOwnedTridentToVanilla(
            Player player,
            InteractionHand hand,
            CallbackInfoReturnable<Boolean> cir) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player instanceof LocalPlayer localPlayer
                && player == localPlayer
                && RiptideFireworkController.forceNormalFirstPersonHand(localPlayer, hand)) {
            cir.setReturnValue(true);
        }
    }
}
