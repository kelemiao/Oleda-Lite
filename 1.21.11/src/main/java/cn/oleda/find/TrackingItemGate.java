package cn.oleda.find;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Determines whether item-gated tracking is active without inspecting item NBT. */
public final class TrackingItemGate {
	private static final String FIREWORK = "minecraft:firework_rocket";
	private static final String TRIDENT = "minecraft:trident";

	private TrackingItemGate() {
	}

	public static boolean shouldTrack(boolean enabled, String mainHandId, String offHandId) {
		return enabled && (isTrackingItem(mainHandId) || isTrackingItem(offHandId));
	}

	public static boolean shouldTrack(boolean enabled, ItemStack mainHand, ItemStack offHand) {
		return enabled && (isTrackingItem(mainHand) || isTrackingItem(offHand));
	}

	private static boolean isTrackingItem(String itemId) {
		return FIREWORK.equals(itemId) || TRIDENT.equals(itemId);
	}

	private static boolean isTrackingItem(ItemStack stack) {
		return stack != null && (stack.is(Items.FIREWORK_ROCKET) || stack.is(Items.TRIDENT));
	}
}
