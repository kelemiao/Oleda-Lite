package cn.oleda.find.mixin;

import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.server.packs.resources.ReloadInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Observes native completion even when vanilla leaves its public reload future pending. */
@Mixin(LoadingOverlay.class)
public interface LoadingOverlayAccess {
    @Accessor("reload")
    ReloadInstance oleda$reload();
}
