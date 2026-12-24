package cn.oleda.find;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.event.events.RenderEvent;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;

/**
 * Baritone 渲染桥(26.2):26.2 删除了 LevelRenderer.renderLevel，
 * 旧 MixinWorldRenderer 无处挂载（已删除）；改为 fabric BEFORE_GIZMOS 事件驱动，
 * 与 ConnectionLineRenderer 同阶段、同 collector 形态。
 * 26.1 仍走 MixinWorldRenderer，本文件仅存在于 26.2 树。
 */
public final class BaritoneRenderHook {

	private BaritoneRenderHook() {
	}

	public static void register() {
		LevelRenderEvents.BEFORE_GIZMOS.register(context -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc.level == null) {
				return;
			}
			float partialTicks = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
			Matrix4f projection = new Matrix4f(context.levelState().cameraRenderState.projectionMatrix);
			RenderEvent event = new RenderEvent(partialTicks, context.poseStack(), projection,
					context.submitNodeCollector());
			for (IBaritone ibaritone : BaritoneAPI.getProvider().getAllBaritones()) {
				ibaritone.getGameEventHandler().onRenderPass(event);
			}
		});
	}
}
