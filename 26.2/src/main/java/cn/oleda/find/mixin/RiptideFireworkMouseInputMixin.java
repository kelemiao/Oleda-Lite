package cn.oleda.find.mixin;

import cn.oleda.find.localflight.RiptideFireworkController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Captures the current vanilla use binding before the right-click delay gate. */
@Mixin(MouseHandler.class)
public abstract class RiptideFireworkMouseInputMixin {
    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void oleda$captureRiptideFireworkMouse(long window, MouseButtonInfo info,
                                                   int action, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (window != mc.getWindow().handle() || mc.player == null
                || mc.options.keyUse == null) {
            return;
        }
        MouseButtonEvent event = new MouseButtonEvent(0.0, 0.0, info);
        if (mc.options.keyAttack != null && mc.options.keyAttack.matchesMouse(event)) {
            RiptideFireworkController.handlePhysicalAttackInput(mc, action);
            return;
        }
        if (mc.options.keyUse.matchesMouse(event)
                && RiptideFireworkController.handlePhysicalUseInput(mc, action)) {
            ci.cancel();
        }
    }
}
