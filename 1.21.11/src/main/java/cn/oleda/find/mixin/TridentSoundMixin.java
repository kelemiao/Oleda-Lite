package cn.oleda.find.mixin;

import cn.oleda.find.FindConfig;
import cn.oleda.find.OledaFind;
import cn.oleda.find.localflight.FlightSoundGate;
import cn.oleda.find.localflight.LocalFlightManager;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SoundManager.class)
public abstract class TridentSoundMixin {
    @Inject(method = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)Lnet/minecraft/client/sounds/SoundEngine$PlayResult;",
            at = @At("HEAD"), cancellable = true)
    private void oleda$suppressTridentDuringFlight(
            SoundInstance sound, CallbackInfoReturnable<SoundEngine.PlayResult> cir) {
        FindConfig config = OledaFind.config();
        if (sound != null && FlightSoundGate.shouldSuppress(
                config != null && config.suppressTridentSoundsDuringFlight,
                LocalFlightManager.isFlightSoundSuppressionActive(),
                sound.getIdentifier().toString())) {
            cir.setReturnValue(SoundEngine.PlayResult.NOT_STARTED);
        }
    }
}
