package cn.oleda.find.mixin;

import cn.oleda.find.localflight.TakeoffMask;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Resolve only in-game null/terrain transitions before init and forced rendering.
 *
 * <p>Belongs to the flight transition, not to any screen: while the take-off mask owns the
 * display, a vanilla {@code Loading terrain} screen or a {@code setScreen(null)} arriving in the
 * middle of a teleport is replaced by the mask's own live phase, so the black-out is never
 * interrupted. Kept in Lite unchanged except for the package; on 26.x the screen lives on
 * {@code Gui} ({@code gui.screen()} / {@code gui.setScreen}), as in the full edition's hook here.
 */
@Mixin(Gui.class)
abstract class FlightScreenMixin {
    @Shadow private boolean clientLevelTeardownInProgress;

    // require = 1 as it was in the full edition's config: a missed target must fail loudly.
    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true, require = 1)
    private Screen oleda$keepFlightPhase(Screen screen) {
        return TakeoffMask.screenForTransition(screen, clientLevelTeardownInProgress);
    }
}
