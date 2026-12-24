package cn.oleda.find.mixin;

import cn.oleda.find.cinematic.FlightCameraDirector;
import cn.oleda.find.cinematic.PinnedPlayerRenderState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把本机玩家渲染位置钉回起飞点，并把本机玩家的渲染姿态恢复为静止站姿。
 * EMF 的自定义模型在固定镜头窗口内由 {@code EmfPinnedModelGuard} 临时隔离。
 *
 * 起飞后玩家一瞬间上天、飞走了,而运镜镜头留在起飞点高空俯视 —— 画面里空无一人,很割裂。
 * GT 没有这个问题的原因很简单:它是 8 秒瞬移,相机与玩家始终同处一地。
	 * 所以我们反过来做:**照常渲染**玩家本体,只把渲染位置钉回起飞点,动画字段恢复为静止站姿。
 *
 * **纯客户端表现**:只改渲染状态(render state),不改实体坐标、不发任何包,
 * 服务端视角、碰撞、判定全部不受影响 —— 服务器看到的仍然是玩家在全速飞行。
 *
 * 注入点是 GT 同款:`EntityRenderer.finalizeRenderState(Entity, EntityRenderState)` 的 TAIL
 * ——正是"实体 → 渲染状态"算完之后,所有可改的字段都在 state 上。
 * 剔除拦不住的部分见 D(玩家实体离镜头几百格会被视锥剔除)。
 */
@Mixin(EntityRenderer.class)
public abstract class H {

	@Inject(
			method = "finalizeRenderState(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)V",
			at = @At("TAIL")
	)
	private void oleda$pinLocalPlayerAtAnchor(Entity entity, EntityRenderState state, CallbackInfo ci) {
		if (entity == null || state == null) return;
		if (!FlightCameraDirector.shouldPinLocalPlayerModel()) return;
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.player == null) return;
		if (entity.getId() != mc.player.getId()) return;
		Vec3 anchor = FlightCameraDirector.pinnedPlayerPos();
		if (anchor == null) return;

		PinnedPlayerRenderState.pin(state, anchor, FlightCameraDirector.pinnedPlayerYaw());
	}
}
