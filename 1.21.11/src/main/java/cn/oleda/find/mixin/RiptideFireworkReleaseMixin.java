package cn.oleda.find.mixin;

import cn.oleda.find.localflight.RiptideFireworkController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Blocks vanilla's implicit menu-open release from becoming a riptide burst. */
@Mixin(MultiPlayerGameMode.class)
public abstract class RiptideFireworkReleaseMixin {
    @Inject(method = "releaseUsingItem", at = @At("HEAD"), cancellable = true)
    private void oleda$suppressImplicitRelease(Player player, CallbackInfo ci) {
        if (RiptideFireworkController.suppressVanillaReleaseDuringInterfaceTransition(
                Minecraft.getInstance())) {
            ci.cancel();
        }
    }
}
