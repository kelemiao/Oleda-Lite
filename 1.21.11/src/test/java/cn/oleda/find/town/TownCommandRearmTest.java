package cn.oleda.find.town;

import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TownCommandRearmTest {
    @Test
    void repeatingACommandAfterDisarmRearmsLandingCapture() throws Exception {
        try {
            TownCommandWatcher.observe("phome rearm-test");
            TownCommandWatcher.disarm();
            TownCommandWatcher.observe("phome rearm-test");
            Field kind = TownCommandWatcher.class.getDeclaredField("armedKind");
            kind.setAccessible(true);
            assertEquals("phome", kind.get(null),
                    "a new teleport must capture its own landing even within the duplicate window");
            assertFalse(TownCommandWatcher.teleported());
        } finally {
            TownCommandWatcher.disarm();
        }
    }
}
