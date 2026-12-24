package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class TakeoffExitHintTest {
    @Test
    void hintRemainsForSevenHundredMillisecondsThenFadesSmoothly() throws Exception {
        Class<?> type = Class.forName("cn.oleda.find.localflight.TakeoffExitHint");
        Constructor<?> constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object hint = constructor.newInstance();
        Method arm = type.getDeclaredMethod("arm", long.class);
        Method alpha = type.getDeclaredMethod("alpha", long.class);
        arm.setAccessible(true);
        alpha.setAccessible(true);
        arm.invoke(hint, 1_000L);

        assertEquals(1.0F, ((Number) alpha.invoke(hint, 1_700L)).floatValue());
        float middle = ((Number) alpha.invoke(hint, 1_850L)).floatValue();
        assertTrue(middle > 0.0F && middle < 1.0F);
        assertEquals(0.0F, ((Number) alpha.invoke(hint, 2_000L)).floatValue());
    }
}
