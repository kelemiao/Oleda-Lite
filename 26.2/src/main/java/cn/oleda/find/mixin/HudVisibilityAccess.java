package cn.oleda.find.mixin;

import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Sets the HUD flag directly; recovery must never synthesize an F1 key/toggle. */
@Mixin(Hud.class)
public interface HudVisibilityAccess {
    @Accessor("isHidden")
    void oleda$setHidden(boolean hidden);
}
