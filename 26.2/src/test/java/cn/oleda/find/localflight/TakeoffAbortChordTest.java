package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class TakeoffAbortChordTest {
    @Test
    void countsThreeCompleteChordsAndIgnoresRepeatAndHeldKeys() throws Exception {
        Class<?> type = Class.forName("cn.oleda.find.localflight.TakeoffAbortChord");
        Constructor<?> constructor = type.getDeclaredConstructor(int.class);
        constructor.setAccessible(true);
        Object chord = constructor.newInstance(3);
        Method event = type.getDeclaredMethod("keyEvent", boolean.class, boolean.class, int.class);
        Method count = type.getDeclaredMethod("count");
        event.setAccessible(true);
        count.setAccessible(true);

        assertFalse((boolean) event.invoke(chord, true, true, 1));
        assertFalse((boolean) event.invoke(chord, true, false, 1));
        assertEquals(1, count.invoke(chord));
        assertFalse((boolean) event.invoke(chord, true, false, 2));
        assertFalse((boolean) event.invoke(chord, true, true, 2));

        for (int attempt = 0; attempt < 2; attempt++) {
            event.invoke(chord, true, true, 0);
            event.invoke(chord, true, false, 0);
            event.invoke(chord, true, false, 1);
            assertEquals(attempt == 1, event.invoke(chord, true, true, 1));
        }
        assertEquals(3, count.invoke(chord));
        assertFalse((boolean) event.invoke(chord, true, true, 1));
    }

    @Test
    void remappedJumpAndInventoryKeysFormTheSamePhysicalChord() throws Exception {
        Class<?> type = Class.forName("cn.oleda.find.localflight.TakeoffAbortChord");
        Constructor<?> constructor = type.getDeclaredConstructor(int.class);
        constructor.setAccessible(true);
        Object chord = constructor.newInstance(3);
        Method event = type.getDeclaredMethod("keyEvent",
                boolean.class, int.class, int.class, int.class, int.class);
        Method count = type.getDeclaredMethod("count");
        event.setAccessible(true);
        count.setAccessible(true);
        int jumpKey = 75;
        int inventoryKey = 73;

        for (int i = 0; i < 3; i++) {
            assertFalse((boolean) event.invoke(chord, true, jumpKey, jumpKey, inventoryKey, 1));
            assertEquals(i == 2,
                    (boolean) event.invoke(chord, true, inventoryKey, jumpKey, inventoryKey, 1));
            event.invoke(chord, true, inventoryKey, jumpKey, inventoryKey, 0);
            event.invoke(chord, true, jumpKey, jumpKey, inventoryKey, 0);
        }
        assertEquals(3, count.invoke(chord));
    }
}
