package cn.oleda.find.mixin;

import cn.oleda.find.cinematic.FlightCameraDirector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 钉住玩家模型时的**剔除豁免**。
 *
 * 起飞后玩家实体离镜头几百格,{@code LevelRenderer} 的实体循环会先调
 * {@code EntityRenderDispatcher.shouldRender} 做视锥剔除 —— 玩家不在镜头视锥里,
 * 于是根本走不到渲染那一步,{@link H} 改渲染状态也就无从谈起。
 * 所以这里在钉住期间强制放行本地玩家,让它进入渲染列表(位置由 pin mixin 钉回起飞点)。
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class D {

	@Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
	private void oleda$keepPinnedLocalPlayer(Entity entity, Frustum frustum,
			double camX, double camY, double camZ, float partialTick,
			CallbackInfoReturnable<Boolean> cir) {
		if (entity == null || !FlightCameraDirector.shouldPinLocalPlayerModel()) return;
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.player == null) return;
		if (entity.getId() == mc.player.getId()) {
			cir.setReturnValue(true);
		}
	}
}
