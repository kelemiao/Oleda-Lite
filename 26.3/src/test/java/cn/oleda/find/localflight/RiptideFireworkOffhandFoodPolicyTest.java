package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class RiptideFireworkOffhandFoodPolicyTest {
    @Test
    void onlyUsableOffhandFoodWinsBeforeAndDuringBackgroundPreparation() {
        Method prioritizesFood = assertDoesNotThrow(() ->
                Class.forName("cn.oleda.find.localflight.RiptideFireworkOffhandFoodPolicy")
                        .getDeclaredMethod("prioritizesFood", boolean.class, boolean.class,
                                boolean.class, boolean.class));
        prioritizesFood.setAccessible(true);

        assertTrue(invoke(prioritizesFood, true, false, true, true));
        assertTrue(invoke(prioritizesFood, true, true, true, true));
        assertFalse(invoke(prioritizesFood, true, false, false, true));
        assertFalse(invoke(prioritizesFood, true, false, true, false));
        assertFalse(invoke(prioritizesFood, false, false, true, true));
    }

    @Test
    void anActiveBackgroundChargeMustStillYieldToUsableOffhandFood() {
        Method prioritizesFood = assertDoesNotThrow(() ->
                Class.forName("cn.oleda.find.localflight.RiptideFireworkOffhandFoodPolicy")
                        .getDeclaredMethod("prioritizesFood", boolean.class, boolean.class,
                                boolean.class, boolean.class));
        prioritizesFood.setAccessible(true);

        assertTrue(invoke(prioritizesFood, true, true, true, true));
    }

    private static boolean invoke(Method method, boolean ownsUse, boolean charging,
                                  boolean offhandFood, boolean canConsume) {
        try {
            return (boolean) method.invoke(null, ownsUse, charging, offhandFood, canConsume);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
