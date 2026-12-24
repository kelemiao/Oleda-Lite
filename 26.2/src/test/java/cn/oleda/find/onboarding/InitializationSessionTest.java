package cn.oleda.find.onboarding;

import cn.oleda.find.FindConfig;
import cn.oleda.find.OledaFind;
import cn.oleda.find.Waypoints;
import cn.oleda.find.secure.SecureSession;
import com.google.gson.JsonParser;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class InitializationSessionTest {
    @TempDir Path game;
    private static java.lang.reflect.Field field(Class<?> type, String name) throws Exception {
        var f = type.getDeclaredField(name); f.setAccessible(true); return f;
    }
    @Test void aCachedIdentityOrAnExhaustedTownRetryNeverPretendsToHaveInitialized() throws Exception {
        var lease = field(SecureSession.class, "leaseUntil");
        var armed = field(SecureSession.class, "armed");
        var townApplied = field(SecureSession.class, "townApplied");
        var townDone = field(SecureSession.class, "townDone");
        var attempts = field(SecureSession.class, "townAttempts");
        var config = field(OledaFind.class, "config");
        Object oldConfig = config.get(null);
        var previous = new java.util.LinkedHashMap<java.lang.reflect.Field, Object>();
        for (String name : java.util.List.of("leaseUntil", "armed", "townApplied", "townDone", "townAttempts",
                "townNextTryAt", "waypointsDone", "waypointsNextTryAt", "nextAttemptAt", "lastDenyReason",
                "initializationMetadataFailure", "initializationTownsFailure")) {
            var f = field(SecureSession.class, name);
            previous.put(f, f.get(null));
        }
        try {
            config.set(null, new FindConfig(game));
            lease.setLong(null, 0); armed.setBoolean(null, false);
            assertFalse(SecureSession.isRegistered());
            assertFalse(SecureSession.initializationMetadataReady());
            assertFalse(SecureSession.initializationTownsReady());
            lease.setLong(null, System.currentTimeMillis() + 60_000);
            townApplied.setBoolean(null, false); townDone.setBoolean(null, false); attempts.setInt(null, 2);
            var failed = SecureSession.class.getDeclaredMethod("townGiveUpOnce", String.class); failed.setAccessible(true);
            failed.invoke(null, "fixture failure");
            assertFalse(townDone.getBoolean(null), "new installs continue retrying after their third failure");
            assertFalse(SecureSession.initializationTownsReady());
            assertTrue(SecureSession.initializationTownsFailure().contains("fixture failure"));
            SecureSession.retryInitialization();
            assertTrue(SecureSession.initializationTownsFailure().isEmpty());
            assertFalse(SecureSession.initializationTownsReady());
            townApplied.setBoolean(null, true);
            assertTrue(SecureSession.initializationTownsReady());
            lease.setLong(null, 0);
            assertFalse(SecureSession.initializationTownsReady());
        } finally {
            config.set(null, oldConfig);
            for (var entry : previous.entrySet()) entry.getKey().set(null, entry.getValue());
        }
    }
    @Test void emptySignedPointListsAreStillACompletedMetadataPreparation() {
        Waypoints.clearSession();
        try {
            assertTrue(Waypoints.applyMetadata(JsonParser.parseString("{\"points\":[],\"groups\":[]}").getAsJsonObject()));
            assertTrue(Waypoints.isLoaded());
        } finally { Waypoints.clearSession(); }
    }
}
