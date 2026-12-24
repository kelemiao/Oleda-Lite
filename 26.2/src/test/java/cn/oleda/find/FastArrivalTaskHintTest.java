package cn.oleda.find;

import cn.oleda.find.secure.SecureSession;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FastArrivalTaskHintTest {
    @Test void taskHintOnlyWakesAuthenticatedDiscoveryAndIsRateLimited() throws Exception {
        Method hint = method("onServerTaskHint");
        Method apply = method("applyServerTaskHint", long.class);
        Map<Field, Object> saved = new LinkedHashMap<>();
        for (String name : new String[]{"pendingServerTaskHint", "lastServerTaskHintAt", "nextDiscoveryAt",
                "channelActive", "channelGraceUntil", "lastPollAt", "lastSeenUpdatedAt", "currentStatus"}) {
            Field value = field(name); saved.put(value, value.get(null));
        }
        try {
            field("pendingServerTaskHint").setBoolean(null, false);
            field("lastServerTaskHintAt").setLong(null, 0L);
            field("nextDiscoveryAt").setLong(null, Long.MAX_VALUE);
            field("channelActive").setBoolean(null, false);
            field("currentStatus").set(null, "");
            SecureSession.clear("task hint fixture");
            hint.invoke(null);
            apply.invoke(null, System.currentTimeMillis());
            assertFalse(field("channelActive").getBoolean(null));
            assertEquals(Long.MAX_VALUE, field("nextDiscoveryAt").getLong(null));
            Method authorize = SecureSession.class.getDeclaredMethod("applyForTest", byte[].class,
                    int.class, long.class, cn.oleda.find.localflight.FlightParams.class);
            authorize.setAccessible(true);
            authorize.invoke(null, new byte[32], 1, System.currentTimeMillis() + 60_000L, null);
            apply.invoke(null, System.currentTimeMillis());
            assertTrue(field("channelActive").getBoolean(null));
            assertEquals(0L, field("nextDiscoveryAt").getLong(null));
            assertEquals(0L, field("lastPollAt").getLong(null));
            assertFalse(field("pendingServerTaskHint").getBoolean(null));
            hint.invoke(null);
            assertFalse(field("pendingServerTaskHint").getBoolean(null), "repeated hints cannot cause read spam");
        } finally {
            SecureSession.clear("task hint cleanup");
            for (var entry : saved.entrySet()) entry.getKey().set(null, entry.getValue());
        }
    }

    private static Field field(String name) throws Exception {
        Field field = FastArrivalClient.class.getDeclaredField(name);
        field.setAccessible(true); return field;
    }

    private static Method method(String name, Class<?>... arguments) {
        Method method = null;
        try { method = FastArrivalClient.class.getDeclaredMethod(name, arguments); }
        catch (NoSuchMethodException ignored) {}
        assertNotNull(method, "authenticated task hint receiver is required");
        method.setAccessible(true); return method;
    }
}
