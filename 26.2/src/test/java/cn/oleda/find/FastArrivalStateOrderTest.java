package cn.oleda.find;

import com.google.gson.JsonObject;
import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FastArrivalStateOrderTest {
    @Test
    void aLateOlderReplyCannotMoveFlightStateBackwards() throws Exception {
        Field at = field("lastSeenUpdatedAt"), status = field("currentStatus");
        Object oldAt = at.get(null), oldStatus = status.get(null);
        try {
            at.setLong(null, 200);
            status.set(null, "flying");
            JsonObject late = new JsonObject();
            late.addProperty("updatedAt", 100);
            late.addProperty("status", "queued");
            var update = FastArrivalClient.class.getDeclaredMethod("updateFromJson", JsonObject.class);
            update.setAccessible(true);
            update.invoke(null, late);
            assertEquals(200, at.getLong(null));
            assertEquals("flying", status.get(null));
        } finally {
            at.set(null, oldAt);
            status.set(null, oldStatus);
        }
    }

    private static Field field(String name) throws Exception {
        Field f = FastArrivalClient.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}
