package cn.oleda.find.mixin;

import cn.oleda.find.cinematic.FlightCameraDirector;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 运镜镜头接管(注入方式参考 MIT 项目 GrandTeleport 的 CameraMixin,但帧来源是
 * 自家 FlightCameraDirector——只在本地飞行运镜段返回非 null,其他时间直接返回,
 * 不碰任何共享状态,不影响其他 mod 的相机逻辑)。
 */
@Mixin(Camera.class)
public abstract class B {
	@Inject(method = "setup", at = @At("TAIL"))
	private void oleda$holdCamera(Level level, Entity focusedEntity, boolean thirdPerson,
			boolean inverseView, float tickProgress, CallbackInfo ci) {
		FlightCameraDirector.Frame frame = FlightCameraDirector.currentFrame(tickProgress);
		if (frame == null) return;
		A accessor = (A) this;
		accessor.oleda$setPosition(frame.pos());
		accessor.oleda$setRotation(frame.yaw(), frame.pitch());
	}
}
