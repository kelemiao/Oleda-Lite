package cn.oleda.find.mixin;

import cn.oleda.find.localflight.RiptideFireworkController;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Captures a keyboard-bound use key, including rebinds exposed by Key Mapping mods. */
@Mixin(KeyboardHandler.class)
public abstract class RiptideFireworkKeyInputMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void oleda$captureRiptideFireworkKey(long window, int action,
                                                 KeyEvent event, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (window != mc.getWindow().handle() || mc.player == null
                || mc.options.keyUse == null || mc.options.keyAttack == null) {
            return;
        }
        if (mc.options.keyAttack.matches(event)) {
            RiptideFireworkController.handlePhysicalAttackInput(mc, action);
            return;
        }
        if (mc.options.keyUse.matches(event)
                && RiptideFireworkController.handlePhysicalUseInput(mc, action)) {
            ci.cancel();
        }
    }
}
