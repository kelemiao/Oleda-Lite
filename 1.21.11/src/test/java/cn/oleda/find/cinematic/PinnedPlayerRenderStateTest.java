package cn.oleda.find.cinematic;

import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.server.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PinnedPlayerRenderStateTest {

	@BeforeAll
	static void bootstrapMinecraftRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void keepsTheExistingStaticPoseWhenNoPlayerModelCompatibilityModIsPresent() {
		AvatarRenderState state = new AvatarRenderState();
		state.pose = Pose.CROUCHING;
		state.isAutoSpinAttack = true;
		state.isInWater = true;
		state.walkAnimationPos = 1.25f;
		state.walkAnimationSpeed = 0.75f;
		state.isFallFlying = true;
		state.isVisuallySwimming = true;
		state.swimAmount = 0.5f;
		state.isCrouching = true;
		state.isPassenger = true;
		state.elytraRotX = 1.0f;
		state.elytraRotY = 2.0f;
		state.elytraRotZ = 3.0f;
		state.isUsingItem = true;
		state.ticksUsingItem = 4.0f;
		state.speedValue = 5.0f;
		state.fallFlyingTimeInTicks = 6.0f;
		state.shouldApplyFlyingYRot = true;
		state.flyingYRot = 7.0f;

		PinnedPlayerRenderState.pin(state, new Vec3(12.5, 64.0, -8.5), 28.0f);

		assertPinnedPosition(state);
		assertEquals(Pose.STANDING, state.pose);
		assertFalse(state.isAutoSpinAttack);
		assertFalse(state.isInWater);
		assertEquals(0.0f, state.walkAnimationPos);
		assertEquals(0.0f, state.walkAnimationSpeed);
		assertFalse(state.isFallFlying);
		assertFalse(state.isVisuallySwimming);
		assertEquals(0.0f, state.swimAmount);
		assertFalse(state.isCrouching);
		assertFalse(state.isPassenger);
		assertEquals(0.0f, state.elytraRotX);
		assertEquals(0.0f, state.elytraRotY);
		assertEquals(0.0f, state.elytraRotZ);
		assertFalse(state.isUsingItem);
		assertEquals(0.0f, state.ticksUsingItem);
		assertEquals(0.0f, state.speedValue);
		assertEquals(0.0f, state.fallFlyingTimeInTicks);
		assertFalse(state.shouldApplyFlyingYRot);
		assertEquals(0.0f, state.flyingYRot);
		assertEquals(28.0f, state.bodyRot);
		assertEquals(28.0f, state.yRot);
		assertEquals(0.0f, state.xRot);
	}

	@Test
	void clearsRiptideAndFlightMotionStateWhenEmfIsPresent() {
		AvatarRenderState state = new AvatarRenderState();
		state.pose = Pose.CROUCHING;
		state.isAutoSpinAttack = true;
		state.isInWater = true;
		state.walkAnimationPos = 1.25f;
		state.walkAnimationSpeed = 0.75f;
		state.bodyRot = 22.0f;
		state.yRot = 28.0f;
		state.xRot = -15.0f;
		state.isFallFlying = true;
		state.isVisuallySwimming = true;
		state.swimAmount = 0.5f;
		state.isCrouching = true;
		state.isPassenger = true;
		state.elytraRotX = 1.0f;
		state.elytraRotY = 2.0f;
		state.elytraRotZ = 3.0f;
		state.isUsingItem = true;
		state.ticksUsingItem = 4.0f;
		state.speedValue = 5.0f;
		state.fallFlyingTimeInTicks = 6.0f;
		state.shouldApplyFlyingYRot = true;
		state.flyingYRot = 7.0f;

		PinnedPlayerRenderState.pin(state, new Vec3(12.5, 64.0, -8.5), 90.0f);

		assertPinnedPosition(state);
		assertEquals(Pose.STANDING, state.pose);
		assertFalse(state.isAutoSpinAttack);
		assertFalse(state.isInWater);
		assertEquals(0.0f, state.walkAnimationPos);
		assertEquals(0.0f, state.walkAnimationSpeed);
		assertEquals(90.0f, state.bodyRot);
		assertEquals(90.0f, state.yRot);
		assertEquals(0.0f, state.xRot);
		assertFalse(state.isFallFlying);
		assertFalse(state.isVisuallySwimming);
		assertEquals(0.0f, state.swimAmount);
		assertFalse(state.isCrouching);
		assertFalse(state.isPassenger);
		assertEquals(0.0f, state.elytraRotX);
		assertEquals(0.0f, state.elytraRotY);
		assertEquals(0.0f, state.elytraRotZ);
		assertFalse(state.isUsingItem);
		assertEquals(0.0f, state.ticksUsingItem);
		assertEquals(0.0f, state.speedValue);
		assertEquals(0.0f, state.fallFlyingTimeInTicks);
		assertFalse(state.shouldApplyFlyingYRot);
		assertEquals(0.0f, state.flyingYRot);
	}

	private static void assertPinnedPosition(AvatarRenderState state) {
		assertEquals(12.5, state.x);
		assertEquals(64.0, state.y);
		assertEquals(-8.5, state.z);
		assertEquals(0.0, state.distanceToCameraSq);
	}
}
