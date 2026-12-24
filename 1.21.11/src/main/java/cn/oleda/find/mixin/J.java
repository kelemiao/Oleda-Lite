package cn.oleda.find.mixin;

import com.mojang.blaze3d.textures.GpuSampler;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 纹理采样器访问器。
 *
 * 为什么需要它:DynamicTexture 构造时把 sampler 定死为
 * {@code RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST)}(字节码实证),
 * 而 1.21.11 的纹理采样器没有 public setter。定格照片是 320 宽的小图被拉到 1920 全屏,
 * 最近邻放大会出来一格一格的方块 —— 这正是用户说的"模糊不细腻"。
 * 换成 clampToEdge + LINEAR 之后放大才真正平滑。
 */
@Mixin(AbstractTexture.class)
public interface J {

	@Mutable
	@Accessor("sampler")
	void oleda$setSampler(GpuSampler sampler);
}
