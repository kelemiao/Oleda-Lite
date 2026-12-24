package cn.oleda.find.cinematic;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PinnedPlayerRenderStateWiringTest {

	@Test
	void playerPinningSanitizesOnlyTheLocalRenderStateAtItsDedicatedMixin() throws Exception {
		String mixin = Files.readString(
				Path.of("src/main/java/cn/oleda/find/mixin/H.java"),
				StandardCharsets.UTF_8
		);
		String pinning = Files.readString(
				Path.of("src/main/java/cn/oleda/find/cinematic/PinnedPlayerRenderState.java"),
				StandardCharsets.UTF_8
		);

		assertTrue(mixin.contains("PinnedPlayerRenderState.pin(state, anchor, FlightCameraDirector.pinnedPlayerYaw());"));
		assertFalse(pinning.contains("isModLoaded("));
		for (String stateField : List.of(
				"bodyRot", "yRot", "xRot", "pose", "isAutoSpinAttack", "isInWater",
				"walkAnimationPos", "walkAnimationSpeed", "isFallFlying", "isVisuallySwimming",
				"swimAmount", "isCrouching", "isPassenger", "elytraRot", "isUsingItem",
				"ticksUsingItem", "speedValue", "fallFlyingTimeInTicks",
				"shouldApplyFlyingYRot", "flyingYRot")) {
			assertFalse(mixin.contains("." + stateField + " ="),
					"Player pinning must not overwrite model state field " + stateField);
		}
	}
}
