package cn.oleda.find.secure;

import cn.oleda.find.*;
import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SessionWaypointFlowTest {
    @TempDir Path game;
    private static java.lang.reflect.Field field(Class<?> type, String name) throws Exception {
        var field = type.getDeclaredField(name); field.setAccessible(true); return field;
    }
    @Test void registrationImmediatelyClearsOldIdentityBackoff() throws Exception {
        var next = field(SecureSession.class, "nextAttemptAt");
        long previous = next.getLong(null);
        try {
            next.setLong(null, System.currentTimeMillis() + 60000);
            SecureSession.onKeyReady();
            assertTrue(next.getLong(null) <= System.currentTimeMillis());
        } finally { next.setLong(null, previous); }
    }
    @Test void signedDelayedCurrentResponseLoadsBundledImagesWithoutDownloadingPackage() throws Exception {
        var pub = field(SecureSession.class, "publicKeyState");
        var kid = field(FastArrivalKeyManager.class, "kid");
        var done = field(SecureSession.class, "waypointsDone");
        var applied = field(SecureSession.class, "waypointsApplied");
        Object oldPub = pub.get(null), oldKid = kid.get(null);
        boolean oldDone = done.getBoolean(null), oldApplied = applied.getBoolean(null);
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        try {
            pub.set(null, pair.getPublic()); kid.set(null, "fixture-kid");
            JsonObject payload = new JsonObject();
            payload.addProperty("status", "current"); payload.addProperty("version", 7);
            payload.addProperty("key", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
            String token = "flow-test-key";
            JsonObject envelope = FastArrivalCrypto.seal(payload, token, "resp");
            envelope.addProperty("ts", System.currentTimeMillis() - 120000);
            byte[] keys = MessageDigest.getInstance("SHA-512").digest(
                    ("xfind-fast-arrival-v1|" + token).getBytes(StandardCharsets.UTF_8));
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(keys, 32, 32, "HmacSHA256"));
            String canonical = "v=1|ts=" + envelope.get("ts").getAsLong() + "|iv=" + envelope.get("iv").getAsString()
                    + "|ct=" + envelope.get("ct").getAsString();
            envelope.addProperty("sig", Base64.getUrlEncoder().withoutPadding().encodeToString(
                    mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8))));
            Signature signer = Signature.getInstance("Ed25519"); signer.initSign(pair.getPrivate());
            signer.update(SecureSession.canonical(envelope, "fixture-kid").getBytes(StandardCharsets.UTF_8));
            envelope.addProperty("s", Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()));
            var apply = SecureSession.class.getDeclaredMethod("applyWaypointsResponse", String.class, FindConfig.class, String.class);
            apply.setAccessible(true);
            FindConfig config = new FindConfig(game);
            apply.invoke(null, envelope.toString(), config, token);
            assertTrue(done.getBoolean(null)); assertTrue(applied.getBoolean(null));
            assertEquals("fixture", Waypoints.points().getFirst().id());
            assertArrayEquals(new byte[]{1,2,3}, Waypoints.image("fixture"));
            assertFalse(Files.exists(Waypoints.packageFile(config.dataDirectory())));
        } finally {
            pub.set(null, oldPub); kid.set(null, oldKid); done.setBoolean(null, oldDone); applied.setBoolean(null, oldApplied);
            Waypoints.clearSession();
        }
    }
}
