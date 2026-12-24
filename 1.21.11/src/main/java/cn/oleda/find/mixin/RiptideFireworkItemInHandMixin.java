package cn.oleda.find.mixin;

import cn.oleda.find.localflight.RiptideFireworkController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * First-person only. Hides the vanilla trident use/spin poses while the
 * opt-in cadence owns a main-hand trident; world rendering is untouched.
 */
@Mixin(value = ItemInHandRenderer.class, priority = 1_100)
public abstract class RiptideFireworkItemInHandMixin {
    @ModifyExpressionValue(
            method = "renderArmWithItem",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/player/AbstractClientPlayer;isUsingItem()Z"))
    private boolean oleda$useNormalHeldPose(boolean original,
                                            @Local(argsOnly = true) InteractionHand hand) {
        Minecraft mc = Minecraft.getInstance();
        return RiptideFireworkController.forceNormalFirstPersonHand(
                mc == null ? null : mc.player, hand)
                ? false : original;
    }

    @ModifyExpressionValue(
            method = "renderArmWithItem",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/player/AbstractClientPlayer;isAutoSpinAttack()Z"))
    private boolean oleda$hideSpinPose(boolean original,
                                       @Local(argsOnly = true) InteractionHand hand) {
        Minecraft mc = Minecraft.getInstance();
        return RiptideFireworkController.forceNormalFirstPersonHand(
                mc == null ? null : mc.player, hand)
                ? false : original;
    }
}
