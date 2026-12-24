package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;

class GearCheckRequirementsTest {
    @Test
    void tridentNeedsEveryConfiguredRequirement() {
        assertTrue(GearCheck.tridentRequirementProblems(true, 1, 3, 0.80).isEmpty());
        assertEquals(
                List.of("缺少激流强化", "缺少经验修补", "耐久附魔低于 III"),
                GearCheck.tridentRequirementProblems(false, 0, 2, 0.80));
        assertEquals(
                List.of("三叉戟耐久不高于 5%"),
                GearCheck.tridentRequirementProblems(true, 1, 3, 0.05));
    }

    @Test
    void momoRiptideRegisteredIdIsTheAuthoritativeEmpoweredMarker() {
        assertTrue(GearCheck.isEmpoweredEnchantment(" momo:riptide ", 1));
        assertTrue(GearCheck.isEmpoweredEnchantment("MOMO:RIPTIDE", 1));
        assertFalse(GearCheck.isEmpoweredEnchantment("momo:riptide", 0));
        assertFalse(GearCheck.isEmpoweredEnchantment("激流强化", 1));
    }

    @Test
    void vanillaRiptideAloneIsNotMistakenForTheCustomEmpoweredEnchantment() {
        assertFalse(GearCheck.isEmpoweredEnchantment("minecraft:riptide", 3));
    }

    @BeforeAll
    static void bootstrapMinecraftRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 26.x binds item components from data; standalone tests have no data reload.
        Items.TRIDENT.builtInRegistryHolder().bindComponents(DataComponentMap.builder()
                .set(DataComponents.MAX_STACK_SIZE, 1)
                .set(DataComponents.MAX_DAMAGE, 250)
                .set(DataComponents.DAMAGE, 0).build());
    }

    /** An enchantment holder that only carries its key (the registered name), which is all StackInfo asks of it. */
    private static Holder<Enchantment> enchant(String registeredName) {
        int colon = registeredName.indexOf(':');
        return Holder.Reference.createStandAlone(new HolderOwner<>() { }, ResourceKey.create(Registries.ENCHANTMENT,
                Identifier.fromNamespaceAndPath(registeredName.substring(0, colon),
                        registeredName.substring(colon + 1))));
    }

    @Test
    void stackInfoKeepsTheEnchantSummaryFormatAndFindsTheEmpoweredEnchantment() {
        // The summary used to be built for every stack on every scan. It is still the same text.
        ItemEnchantments.Mutable enchants = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        enchants.set(enchant("minecraft:unbreaking"), 3);
        enchants.set(enchant("momo:riptide"), 1);
        ItemStack trident = new ItemStack(Items.TRIDENT);
        trident.set(DataComponents.ENCHANTMENTS, enchants.toImmutable());

        GearCheck.StackInfo enchanted = new GearCheck.StackInfo(-2, false, true, trident);
        assertTrue(enchanted.hasEmpoweredEnchantment);
        assertEquals(Set.of("minecraft:unbreaking=3", "momo:riptide=1"),
                Set.copyOf(java.util.Arrays.asList(enchanted.enchantSummary().split(","))));
        assertEquals(enchanted.enchantSummary(), enchanted.enchantSummary());

        ItemStack plain = new ItemStack(Items.TRIDENT);
        plain.set(DataComponents.ENCHANTMENTS, new ItemEnchantments.Mutable(ItemEnchantments.EMPTY).toImmutable());
        GearCheck.StackInfo bare = new GearCheck.StackInfo(3, false, false, plain);
        assertFalse(bare.hasEmpoweredEnchantment);
        assertEquals("", bare.enchantSummary());

        GearCheck.StackInfo untouched = new GearCheck.StackInfo(4, false, false, new ItemStack(Items.TRIDENT));
        assertFalse(untouched.hasEmpoweredEnchantment);
        assertEquals("", untouched.enchantSummary());
    }
}
