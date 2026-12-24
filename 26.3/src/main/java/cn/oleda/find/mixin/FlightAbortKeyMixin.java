package cn.oleda.find.mixin;

import cn.oleda.find.localflight.TakeoffMask;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The "leave the task" key chord of a flight is read from the raw key transitions, before any
 * Screen or the mod's own hooks can consume them, and also while no mask is on screen.
 * Repeats do not count, and the task-wide counter survives Screen changes.
 */
@Environment(EnvType.CLIENT)
@Mixin(KeyboardHandler.class)
abstract class FlightAbortKeyMixin {
    // require = 1 as it was in the full edition's config: a missed target must fail loudly.
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true, require = 1)
    private void oleda$flightAbortKey(long window, int action, KeyEvent key, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (window == mc.getWindow().handle() && TakeoffMask.handleAbortKey(key.key(), action)) {
            ci.cancel();
        }
    }
}
