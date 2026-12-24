package cn.oleda.find.mixin;

import cn.oleda.find.localflight.RiptideFireworkController;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Restores ordinary on-foot movement only while the opted-in mode owns a trident charge. */
@Mixin(LocalPlayer.class)
public abstract class RiptideFireworkMovementMixin {
    @ModifyReturnValue(method = "isSlowDueToUsingItem", at = @At("RETURN"))
    private boolean oleda$allowSprintDuringRiptideFirework(boolean original) {
        return RiptideFireworkController.normalMovementSlowdown(
                original, (LocalPlayer) (Object) this);
    }

    @ModifyReturnValue(method = "itemUseSpeedMultiplier", at = @At("RETURN"))
    private float oleda$removeUseSpeedPenaltyDuringRiptideFirework(float original) {
        return RiptideFireworkController.movementCompensationActive(
                (LocalPlayer) (Object) this) ? 1.0f : original;
    }

    @ModifyReturnValue(method = "canStartSprinting", at = @At("RETURN"))
    private boolean oleda$restoreSprintEligibilityDuringRiptideFirework(boolean original) {
        return RiptideFireworkController.sprintEligibilityOverride(
                (LocalPlayer) (Object) this) || original;
    }
}
