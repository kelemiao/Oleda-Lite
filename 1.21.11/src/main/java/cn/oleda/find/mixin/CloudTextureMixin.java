package cn.oleda.find.mixin;

import cn.oleda.find.CloudUiAssets;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.InputStream;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;

/** Replaces the bundled 256x256 structure thumbnail with the downloaded original. */
@Mixin(TextureContents.class)
public abstract class CloudTextureMixin {
    @WrapMethod(method = "load")
    private static TextureContents oleda$loadCloudTexture(ResourceManager resources, Identifier id,
                                                           Operation<TextureContents> original)
            throws IOException {
        if ("oleda".equals(id.getNamespace())
                && "textures/gui/structure_side.png".equals(id.getPath())) {
            try (InputStream input = CloudUiAssets.open(id.getPath())) {
                if (input != null) return new TextureContents(NativeImage.read(input), null);
            } catch (IOException ignored) {}
        }
        return original.call(resources, id);
    }
}
