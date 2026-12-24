package cn.oleda.find.mixin;

import cn.oleda.find.localflight.FlightController;
import cn.oleda.find.localflight.RiptideFireworkController;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Routes only the opted-in trident use through the manual riptide cadence. */
@Mixin(Minecraft.class)
public abstract class RiptideFireworkUseMixin {
    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void oleda$routeRiptideFireworkUse(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        if (FlightController.interceptVanillaUseStart(mc)
                || RiptideFireworkController.interceptUseStart(mc)) {
            ci.cancel();
        }
    }
}
