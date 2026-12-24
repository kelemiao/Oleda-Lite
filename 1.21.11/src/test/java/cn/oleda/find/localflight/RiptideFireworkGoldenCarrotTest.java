package cn.oleda.find.localflight;

import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RiptideFireworkGoldenCarrotTest {
    @BeforeAll
    static void bootstrapMinecraftRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void goldenCarrotIsRecognizedAsFoodFromItsRealItemStack() {
        ItemStack goldenCarrot = new ItemStack(Items.GOLDEN_CARROT);

        assertTrue(goldenCarrot.has(DataComponents.FOOD));
    }

    @Test
    void alwaysEdibleFoodRemainsUsableAtFullHunger() {
        ItemStack enchantedGoldenApple = new ItemStack(Items.ENCHANTED_GOLDEN_APPLE);

        assertTrue(enchantedGoldenApple.get(DataComponents.FOOD).canAlwaysEat());
    }
}
