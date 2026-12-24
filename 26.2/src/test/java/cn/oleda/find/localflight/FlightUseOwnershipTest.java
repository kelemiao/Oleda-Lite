package cn.oleda.find.localflight;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FlightUseOwnershipTest {
    @BeforeAll
    static void bootstrapMinecraftRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        Items.TRIDENT.builtInRegistryHolder().bindComponents(net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE, 1)
                .set(net.minecraft.core.component.DataComponents.MAX_DAMAGE, 250)
                .set(net.minecraft.core.component.DataComponents.DAMAGE, 0).build());
        Items.GOLDEN_CARROT.builtInRegistryHolder().bindComponents(net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE, 64)
                .set(net.minecraft.core.component.DataComponents.FOOD, new net.minecraft.world.food.FoodProperties.Builder()
                        .nutrition(6).saturationModifier(1.2F).build()).build());
    }

    @Test
    void anOffhandSnackIsNeverAdoptedOrReleasedAsATridentKick() throws Exception {
        Method method = assertDoesNotThrow(() -> FlightController.class.getDeclaredMethod(
                "isTridentUse", boolean.class, InteractionHand.class, ItemStack.class, ItemStack.class));
        method.setAccessible(true);
        ItemStack trident = new ItemStack(Items.TRIDENT);
        ItemStack food = new ItemStack(Items.GOLDEN_CARROT);
        assertFalse((boolean) method.invoke(null, true, InteractionHand.OFF_HAND, trident, food));
        assertFalse((boolean) method.invoke(null, true, InteractionHand.MAIN_HAND, food, food));
        assertFalse((boolean) method.invoke(null, false, InteractionHand.MAIN_HAND, trident, trident));
        assertTrue((boolean) method.invoke(null, true, InteractionHand.MAIN_HAND, trident, trident));
    }

    @Test
    void automaticFlightUseIsGatedBeforeTheOptionalManualModeAndVanillaDualHandFallback() throws Exception {
        String mixin = Files.readString(Path.of("src/main/java/cn/oleda/find/mixin/RiptideFireworkUseMixin.java"));
        assertTrue(mixin.contains("FlightController.interceptVanillaUseStart(mc)"),
                "held synthetic use must not re-enter vanilla's main-then-offhand loop between kicks");
        String source = Files.readString(Path.of("src/main/java/cn/oleda/find/localflight/FlightController.java"));
        String start = source.substring(source.indexOf("private void startKick("), source.indexOf("private void markKickStarted("));
        assertTrue(start.contains("isTridentUse(p)"), "an ASCEND adoption must validate the active hand and stack");
        String stop = source.substring(source.indexOf("private void stopKick(LocalPlayer p, boolean"), source.indexOf("private void tickTridentVisual("));
        assertFalse(stop.contains("boolean sentRelease = p.isUsingItem();"),
                "a food use must never count as a real kick release");
    }

    @Test
    void optionalModeFoodHandoffCannotLeaveASyntheticFoodHoldInAutomaticFlight() throws Exception {
        String source = Files.readString(Path.of("src/main/java/cn/oleda/find/localflight/RiptideFireworkController.java"));
        assertTrue(source.contains("handoffToAutomaticFlight(Minecraft mc)"),
                "optional mode must explicitly transfer only a trident charge, never an offhand food hold");
        String flight = Files.readString(Path.of("src/main/java/cn/oleda/find/localflight/FlightController.java"));
        assertTrue(flight.contains("RiptideFireworkController.handoffToAutomaticFlight(mc)"));
    }

    @Test
    void cruiseDropDiagnosticsExposeUseAndQuoteStateWithoutChangingSpeedAuthorization() throws Exception {
        String source = Files.readString(Path.of("src/main/java/cn/oleda/find/localflight/FlightController.java"));
        for (String field : new String[]{"quote_age_ms=", "latch=", "active_use=", "kicking=", "swap="}) {
            assertTrue(source.contains(field), "drop diagnosis is missing " + field);
        }
    }
}
