package cn.oleda.find.mixin;

import cn.oleda.find.localflight.RiptideFireworkController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Cancels a private riptide charge before vanilla releases all held key mappings. */
@Mixin(Gui.class)
public abstract class RiptideFireworkScreenOpenMixin {
    @Inject(method = "setScreen", at = @At("HEAD"))
    private void oleda$cancelRiptideChargeBeforeScreen(Screen screen, CallbackInfo ci) {
        if (screen != null) {
            RiptideFireworkController.beforeScreenOpens(Minecraft.getInstance());
        }
    }
}
