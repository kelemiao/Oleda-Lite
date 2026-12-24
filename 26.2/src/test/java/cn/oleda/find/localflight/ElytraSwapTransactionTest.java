package cn.oleda.find.localflight;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises the production transaction, with real stacks and a deterministic container boundary. */
class ElytraSwapTransactionTest {
    @BeforeAll
    static void bootstrapMinecraftRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 26.x binds item components from data; standalone tests have no data reload.
        Items.ELYTRA.builtInRegistryHolder().bindComponents(net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE, 1)
                .set(net.minecraft.core.component.DataComponents.MAX_DAMAGE, 432)
                .set(net.minecraft.core.component.DataComponents.DAMAGE, 0).build());
        Items.TRIDENT.builtInRegistryHolder().bindComponents(net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE, 1)
                .set(net.minecraft.core.component.DataComponents.MAX_DAMAGE, 250)
                .set(net.minecraft.core.component.DataComponents.DAMAGE, 0).build());
        Items.DIAMOND.builtInRegistryHolder().bindComponents(net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE, 64).build());
        Items.EMERALD.builtInRegistryHolder().bindComponents(net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE, 64).build());
    }

    @Test
    void hotbarSpareUsesOneAtomicChestSwapAndNeverTouchesTheSelectedTrident() throws Exception {
        Fixture f = new Fixture(44);
        assertFalse(f.tick(1_000));
        assertEquals(List.of("6:8"), f.clicks);
        assertTrue(f.tick(1_400));
        assertTrue(f.slots[6].getDamageValue() < 100);
        assertEquals(390, f.slots[44].getDamageValue());
        assertTrue(f.slots[36].is(Items.TRIDENT));
        assertEquals(1, f.reopens);
    }

    @Test
    void fullInventorySpareUsesThreeOrderedVerifiedSwapsAndRestoresTheBuffer() throws Exception {
        Fixture f = new Fixture(9);
        for (int i = 37; i <= 44; i++) f.slots[i] = new ItemStack(Items.DIAMOND, 64);
        ItemStack originalBuffer = f.slots[37].copy();
        assertFalse(f.tick(1_000));
        assertEquals(List.of("9:1"), f.clicks);
        assertFalse(f.tick(1_399));
        assertEquals(1, f.clicks.size(), "no next click before the previous stage settles");
        assertFalse(f.tick(1_400));
        assertEquals(List.of("9:1", "6:1"), f.clicks);
        assertFalse(f.tick(1_800));
        assertTrue(f.tick(2_200));
        assertEquals(List.of("9:1", "6:1", "9:1"), f.clicks);
        assertTrue(ItemStack.matches(originalBuffer, f.slots[37]));
        assertEquals(390, f.slots[9].getDamageValue());
        assertEquals(40, f.slots[6].getDamageValue());
        assertTrue(f.slots[36].is(Items.TRIDENT));
        assertEquals(1, f.reopens);
    }

    @Test
    void rejectedSwapExitsWithoutBlindRetryAndResetCannotEraseFailureBackoff() throws Exception {
        Fixture f = new Fixture(44);
        f.rejectClicks = true;
        assertFalse(f.tick(1_000));
        assertFalse(f.tick(1_400));
        f.reset(1_450);
        for (long now = 1_800; now < 11_400; now += 400) assertFalse(f.tick(now));
        assertEquals(List.of("6:8"), f.clicks);
        assertEquals(0, f.reopens, "failed/no-op swaps must not force a glide restart");
        assertEquals(390, f.slots[6].getDamageValue());
    }

    @Test
    void repeatedFailuresHaveABoundedBudgetEvenAcrossResets() throws Exception {
        Fixture f = new Fixture(44);
        f.rejectClicks = true;
        for (long now : new long[]{1_000, 12_000, 23_000, 34_000, 45_000, 56_000}) {
            f.tick(now);
            f.tick(now + 400);
            f.reset(now + 500);
        }
        assertEquals(3, f.clicks.size(), "three failed transactions exhaust the player-session budget");
    }

    @Test
    void foreignMenuOrOccupiedCursorNeverStartsOrContinuesInventoryWork() throws Exception {
        Fixture f = new Fixture(9);
        f.safe = false;
        f.tick(1_000);
        assertTrue(f.clicks.isEmpty());
        f.safe = true;
        f.tick(3_000);
        assertEquals(List.of("9:1"), f.clicks);
        f.safe = false;
        f.tick(3_400);
        assertEquals(1, f.clicks.size(), "do not close, steal or click through another menu/cursor");
    }

    @Test
    void unexpectedSlotContentsAbortRatherThanOverwritingUserChanges() throws Exception {
        Fixture f = new Fixture(9);
        f.tick(1_000);
        f.slots[37] = new ItemStack(Items.EMERALD, 12);
        f.tick(1_400);
        assertEquals(1, f.clicks.size());
        assertTrue(f.slots[37].is(Items.EMERALD));
        assertEquals(12, f.slots[37].getCount());
        assertEquals(0, f.reopens);
    }

    @Test
    void aHotbarOfTridentsHasNoSafeStagingBuffer() throws Exception {
        Fixture f = new Fixture(9);
        for (int i = 37; i <= 44; i++) f.slots[i] = new ItemStack(Items.TRIDENT);
        f.tick(1_000);
        assertTrue(f.clicks.isEmpty());
    }

    @Test
    void normalAirborneDurabilityChangesDoNotInvalidateAnOtherwiseExactSwap() throws Exception {
        Fixture f = new Fixture(44);
        f.tick(1_000);
        f.slots[6].setDamageValue(41);
        assertTrue(f.tick(1_400));
        assertEquals(1, f.clicks.size());
    }

    @Test
    void twoIdenticallyNamedElytrasDoNotMakeARejectedSwapLookSuccessful() throws Exception {
        Fixture f = new Fixture(44);
        f.rejectClicks = true;
        f.tick(1_000);
        f.slots[6].setDamageValue(391);
        assertFalse(f.tick(1_400));
        assertEquals(0, f.reopens);
        assertEquals(391, f.slots[6].getDamageValue());
    }

    @Test
    void rejectedSwapPlusMendingOfTheOldChestDoesNotCountAsSuccess() throws Exception {
        Fixture f = new Fixture(44);
        f.rejectClicks = true;
        f.tick(1_000);
        f.slots[6].setDamageValue(389);
        assertFalse(f.tick(1_400));
        assertEquals(0, f.reopens);
    }

    @Test
    void nearlyEqualSpareAndMendingCannotHideARejectedAtomicSwap() throws Exception {
        Fixture f = new Fixture(44);
        f.slots[44].setDamageValue(387);
        f.rejectClicks = true;
        f.tick(1_000);
        f.slots[6].setDamageValue(389);
        assertFalse(f.tick(1_400));
        assertEquals(0, f.reopens);
    }

    @Test
    void theFlightMaskIsAllowedWhileOtherScreensContainersAndCursorStillBlock() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/cn/oleda/find/localflight/ElytraSwap.java"));
        String compact = source.replaceAll("\\s+", " ");
        assertTrue(compact.contains("instanceof TakeoffMask"),
                "automatic flight's own screen must not disable the entire elytra swap path");
        assertTrue(compact.contains("player.containerMenu == player.inventoryMenu"));
        assertTrue(compact.contains("player.inventoryMenu.getCarried().isEmpty()"));
    }

    private static final class Fixture {
        final ItemStack[] slots = new ItemStack[46];
        final List<String> clicks = new ArrayList<>();
        final Object engine;
        final Object access;
        final Method tick;
        final Method reset;
        boolean safe = true;
        boolean rejectClicks;
        int reopens;

        Fixture(int spareSlot) throws Exception {
            Arrays.fill(slots, ItemStack.EMPTY);
            slots[6] = elytra(390);
            slots[spareSlot] = elytra(40);
            slots[36] = new ItemStack(Items.TRIDENT);
            Class<?> engineType = assertDoesNotThrow(() ->
                    Class.forName("cn.oleda.find.localflight.ElytraSwap$Transaction"),
                    "a verified bounded transaction must replace the occupied-chest QUICK_MOVE loop");
            Class<?> accessType = Class.forName("cn.oleda.find.localflight.ElytraSwap$InventoryAccess");
            Constructor<?> constructor = engineType.getDeclaredConstructor();
            constructor.setAccessible(true);
            engine = constructor.newInstance();
            tick = engineType.getDeclaredMethod("tick", accessType, long.class);
            tick.setAccessible(true);
            reset = engineType.getDeclaredMethod("reset", long.class);
            reset.setAccessible(true);
            access = Proxy.newProxyInstance(accessType.getClassLoader(), new Class<?>[]{accessType},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "safe", "canStart", "canSwap" -> safe;
                        case "selectedSlot" -> 0;
                        case "stack" -> slots[(int) args[0]];
                        case "swap" -> {
                            int slot = (int) args[0];
                            int button = (int) args[1];
                            clicks.add(slot + ":" + button);
                            if (!rejectClicks) {
                                ItemStack old = slots[slot];
                                slots[slot] = slots[36 + button];
                                slots[36 + button] = old;
                            }
                            yield null;
                        }
                        case "reopen" -> { reopens++; yield null; }
                        default -> throw new AssertionError(method.getName());
                    });
        }

        boolean tick(long now) throws Exception { return (boolean) tick.invoke(engine, access, now); }
        void reset(long now) throws Exception { reset.invoke(engine, now); }
        private static ItemStack elytra(int damage) {
            ItemStack stack = new ItemStack(Items.ELYTRA);
            stack.setDamageValue(damage);
            return stack;
        }
    }
}
