package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TrackingItemGateTest {

	@Test
	void followsWhenEnabledAndFireworkIsInEitherHand() {
		assertTrue(TrackingItemGate.shouldTrack(true, "minecraft:firework_rocket", "minecraft:stick"));
		assertTrue(TrackingItemGate.shouldTrack(true, "minecraft:stick", "minecraft:firework_rocket"));
	}

	@Test
	void followsWhenEnabledAndTridentIsInEitherHand() {
		assertTrue(TrackingItemGate.shouldTrack(true, "minecraft:trident", "minecraft:stick"));
		assertTrue(TrackingItemGate.shouldTrack(true, "minecraft:stick", "minecraft:trident"));
	}

	@Test
	void ignoresNbtBecauseOnlyTheItemIdIsUsed() {
		assertTrue(TrackingItemGate.shouldTrack(true, "minecraft:firework_rocket", ""));
	}

	@Test
	void doesNotFollowWhenDisabledOrHoldingOtherItems() {
		assertFalse(TrackingItemGate.shouldTrack(false, "minecraft:firework_rocket", "minecraft:trident"));
		assertFalse(TrackingItemGate.shouldTrack(true, "minecraft:stick", "minecraft:shield"));
	}
}
