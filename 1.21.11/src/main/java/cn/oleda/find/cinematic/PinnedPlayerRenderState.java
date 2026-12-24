package cn.oleda.find.cinematic;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;

public final class PinnedPlayerRenderState {

	private PinnedPlayerRenderState() {
	}

	public static void pin(EntityRenderState state, Vec3 anchor) {
		pin(state, anchor, 0.0f);
	}

	public static void pin(EntityRenderState state, Vec3 anchor, float yaw) {
		state.x = anchor.x;
		state.y = anchor.y;
		state.z = anchor.z;
		state.distanceToCameraSq = 0.0;

		if (!(state instanceof LivingEntityRenderState living)) return;

		living.bodyRot = yaw;
		living.yRot = yaw;
		living.xRot = 0.0f;
		living.pose = Pose.STANDING;
		living.isAutoSpinAttack = false;
		living.isInWater = false;
		living.walkAnimationPos = 0.0f;
		living.walkAnimationSpeed = 0.0f;

		if (!(living instanceof HumanoidRenderState human)) return;
		human.isFallFlying = false;
		human.isVisuallySwimming = false;
		human.swimAmount = 0.0f;
		human.isCrouching = false;
		human.isPassenger = false;
		human.elytraRotX = 0.0f;
		human.elytraRotY = 0.0f;
		human.elytraRotZ = 0.0f;
		human.isUsingItem = false;
		human.ticksUsingItem = 0.0f;
		human.speedValue = 0.0f;

		if (human instanceof AvatarRenderState avatar) {
			avatar.fallFlyingTimeInTicks = 0.0f;
			avatar.shouldApplyFlyingYRot = false;
			avatar.flyingYRot = 0.0f;
		}
	}
}
