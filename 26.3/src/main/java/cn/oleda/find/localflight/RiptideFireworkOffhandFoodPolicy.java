package cn.oleda.find.localflight;

/** Gives consumable offhand food absolute priority over a controller-owned trident use. */
final class RiptideFireworkOffhandFoodPolicy {
    private RiptideFireworkOffhandFoodPolicy() {
    }

    static boolean prioritizesFood(boolean ownsUse, boolean charging,
                                   boolean offhandFood, boolean canConsume) {
        // The controller prepares its next legal trident use in the background.
        // That prepared use must still yield when the player right-clicks usable
        // offhand food, otherwise rapid mode toggling makes food appear broken.
        return ownsUse && offhandFood && canConsume;
    }
}
