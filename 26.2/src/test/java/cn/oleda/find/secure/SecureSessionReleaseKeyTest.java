package cn.oleda.find.secure;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;
import com.google.gson.JsonObject;
import cn.oleda.find.FastArrivalCrypto;
import cn.oleda.find.FastArrivalKeyManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SecureSessionReleaseKeyTest {
    @Test void signedClaimDeltaIsBoundToTheFullCipherAndClearedWithItsSession() throws Exception {
        Field pub = field(SecureSession.class, "publicKeyState");
        Field kid = field(FastArrivalKeyManager.class, "kid");
        Object oldPub = pub.get(null), oldKid = kid.get(null);
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        try {
            SecureSession.clear("release delta test");
            pub.set(null, pair.getPublic());
            kid.set(null, "release-fixture-kid");
            applyClaim(payload(validDelta()), pair, false);
            Object delta = deltaFor("1.2.70", "a".repeat(64));
            assertNotNull(delta, "only the verified claim may authorize a delta");
            assertNull(deltaFor("1.2.71", "a".repeat(64)));
            assertNull(deltaFor("1.2.70", "d".repeat(64)), "patch SHA must never identify a release key");
            assertNull(SecureSession.releaseKeyFor("1.2.70", "d".repeat(64)));
            byte[] key = SecureSession.releaseKeyFor("1.2.70", "a".repeat(64));
            assertNotNull(key);
            Arrays.fill(key, (byte) 0);
            assertEquals(17, SecureSession.releaseKeyFor("1.2.70", "a".repeat(64))[0]);
            SecureSession.clear("release delta test");
            assertNull(deltaFor("1.2.70", "a".repeat(64)));
            assertNull(SecureSession.releaseKeyFor("1.2.70", "a".repeat(64)));
        } finally {
            SecureSession.clear("release delta cleanup");
            pub.set(null, oldPub); kid.set(null, oldKid);
        }
    }

    @Test void invalidOptionalDeltaLeavesTheFullReleaseKeyUsableAndReplacesOldMetadata() throws Exception {
        Field pub = field(SecureSession.class, "publicKeyState");
        Field kid = field(FastArrivalKeyManager.class, "kid");
        Object oldPub = pub.get(null), oldKid = kid.get(null);
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        try {
            SecureSession.clear("release delta test");
            pub.set(null, pair.getPublic()); kid.set(null, "release-fixture-kid");
            applyClaim(payload(validDelta()), pair, false);
            assertNotNull(deltaFor("1.2.70", "a".repeat(64)));
            for (String field : new String[]{"fullCipherSha256", "targetVersion", "codec", "baseBytes", "sources"}) {
                JsonObject invalid = validDelta();
                if (field.equals("baseBytes")) invalid.addProperty(field, 0);
                else if (field.equals("sources")) invalid.add(field, new com.google.gson.JsonArray());
                else invalid.addProperty(field, "invalid");
                applyClaim(payload(invalid), pair, false);
                assertNull(deltaFor("1.2.70", "a".repeat(64)), field);
                assertNotNull(SecureSession.releaseKeyFor("1.2.70", "a".repeat(64)), field);
            }
            applyClaim(payload(null), pair, false);
            assertNull(deltaFor("1.2.70", "a".repeat(64)));
            assertNotNull(SecureSession.releaseKeyFor("1.2.70", "a".repeat(64)));
        } finally {
            SecureSession.clear("release delta cleanup");
            pub.set(null, oldPub); kid.set(null, oldKid);
        }
    }

    @Test void unsignedOrStaleClaimCannotAuthorizeDelta() throws Exception {
        Field pub = field(SecureSession.class, "publicKeyState");
        Field kid = field(FastArrivalKeyManager.class, "kid");
        Object oldPub = pub.get(null), oldKid = kid.get(null);
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        try {
            SecureSession.clear("release delta test");
            pub.set(null, pair.getPublic()); kid.set(null, "release-fixture-kid");
            applyClaim(payload(validDelta()), pair, true);
            assertNull(deltaFor("1.2.70", "a".repeat(64)));
            applyClaim(payload(validDelta()), pair, false);
            assertNotNull(deltaFor("1.2.70", "a".repeat(64)));
            field(SecureSession.class, "leaseUntil").setLong(null, System.currentTimeMillis() - 1);
            assertNull(deltaFor("1.2.70", "a".repeat(64)));
        } finally {
            SecureSession.clear("release delta cleanup");
            pub.set(null, oldPub); kid.set(null, oldKid);
        }
    }

    private static JsonObject payload(JsonObject delta) {
        JsonObject payload = new JsonObject();
        payload.addProperty("v", 3);
        payload.addProperty("kid", "release-fixture-kid");
        payload.addProperty("player", "ReleaseTestPlayer");
        payload.addProperty("sessionId", "releasefixture12345678");
        payload.addProperty("leaseUntil", System.currentTimeMillis() + 600_000);
        JsonObject data = new JsonObject();
        data.addProperty("k", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        data.addProperty("ver", 1); payload.add("dataKey", data);
        JsonObject release = new JsonObject();
        byte[] key = new byte[32]; Arrays.fill(key, (byte) 17);
        release.addProperty("k", Base64.getUrlEncoder().withoutPadding().encodeToString(key));
        release.addProperty("version", "1.2.70"); release.addProperty("sha256", "a".repeat(64));
        if (delta != null) release.add("delta", delta);
        payload.add("releaseKey", release);
        return payload;
    }

    private static JsonObject validDelta() {
        JsonObject delta = new JsonObject();
        delta.addProperty("codec", "oleda-copy-add-v1");
        delta.addProperty("baseSha256", "b".repeat(64)); delta.addProperty("baseBytes", 200);
        delta.addProperty("targetSha256", "c".repeat(64)); delta.addProperty("targetBytes", 300);
        delta.addProperty("patchSha256", "d".repeat(64)); delta.addProperty("patchBytes", 180);
        delta.addProperty("fullCipherSha256", "a".repeat(64)); delta.addProperty("targetVersion", "1.2.70");
        var sources = new com.google.gson.JsonArray();
        JsonObject source = new JsonObject(); source.addProperty("name", "Oleda");
        source.addProperty("url", "https://edge.olela.online/client-releases/Oleda-Versionpack-1.2.70.oledadeltaenc");
        sources.add(source); delta.add("sources", sources);
        return delta;
    }

    private static void applyClaim(JsonObject payload, KeyPair pair, boolean badSignature) throws Exception {
        String token = "signed-release-test-identity";
        Field identityKey = field(FastArrivalKeyManager.class, "key");
        Object oldKey = identityKey.get(null);
        identityKey.set(null, token);
        try {
        JsonObject waiting = new JsonObject();
        waiting.addProperty("v", 3); waiting.addProperty("phase", "waiting");
        waiting.addProperty("kid", "release-fixture-kid");
        waiting.addProperty("player", "ReleaseTestPlayer");
        waiting.addProperty("sessionId", "releasefixture12345678");
        JsonObject bootstrap = FastArrivalCrypto.seal(waiting, token, "resp");
        Signature bootstrapSigner = Signature.getInstance("Ed25519"); bootstrapSigner.initSign(pair.getPrivate());
        bootstrapSigner.update(SecureSession.canonical(bootstrap, "release-fixture-kid").getBytes(StandardCharsets.UTF_8));
        bootstrap.addProperty("s", Base64.getUrlEncoder().withoutPadding().encodeToString(bootstrapSigner.sign()));
        Method arm = SecureSession.class.getDeclaredMethod("handleBootstrap", String.class, String.class, int.class, String.class);
        arm.setAccessible(true);
        arm.invoke(null, bootstrap.toString(), "ReleaseTestPlayer", SecureSession.resourceConnection(), token);
        JsonObject envelope = FastArrivalCrypto.seal(payload, token, "resp");
        Signature signer = Signature.getInstance("Ed25519"); signer.initSign(pair.getPrivate());
        signer.update(SecureSession.canonical(envelope, "release-fixture-kid").getBytes(StandardCharsets.UTF_8));
        byte[] sig = signer.sign(); if (badSignature) sig[0] ^= 1;
        envelope.addProperty("s", Base64.getUrlEncoder().withoutPadding().encodeToString(sig));
        Method claim = SecureSession.class.getDeclaredMethod("claimApply", String.class, String.class,
                String.class, String.class, String.class, int.class);
        claim.setAccessible(true);
        claim.invoke(null, envelope.toString(), "ReleaseTestPlayer", "release-fixture-kid", token,
                "releasefixture12345678", SecureSession.resourceConnection());
        } finally { identityKey.set(null, oldKey); }
    }

    private static Object deltaFor(String version, String digest) throws Exception {
        Method get = null;
        try { get = SecureSession.class.getDeclaredMethod("releaseDeltaFor", String.class, String.class); }
        catch (NoSuchMethodException ignored) {}
        assertNotNull(get, "signed release delta retrieval is required");
        return get.invoke(null, version, digest);
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field value = type.getDeclaredField(name); value.setAccessible(true); return value;
    }

    @Test
    void releaseKeyIsBoundToVersionAndCiphertextDigestAndReturnedAsACopy() throws Exception {
        Method apply = null;
        Method get = null;
        try {
            apply = SecureSession.class.getDeclaredMethod(
                    "applyReleaseKeyForTest", byte[].class, String.class, String.class);
            get = SecureSession.class.getDeclaredMethod(
                    "releaseKeyFor", String.class, String.class);
        } catch (NoSuchMethodException ignored) {
        }
        assertNotNull(apply, "session must accept the server-provided per-release key");
        assertNotNull(get, "updater must retrieve only the matching release key");
        apply.setAccessible(true);
        get.setAccessible(true);
        Method session = SecureSession.class.getDeclaredMethod(
                "applyForTest", byte[].class, int.class, long.class,
                cn.oleda.find.localflight.FlightParams.class);
        session.setAccessible(true);
        session.invoke(null, new byte[32], 1, System.currentTimeMillis() + 60_000L, null);

        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 9);
        String digest = "a".repeat(64);
        apply.invoke(null, key, "1.2.68", digest);

        byte[] returned = (byte[]) get.invoke(null, "1.2.68", digest);
        assertArrayEquals(key, returned);
        returned[0] = 0;
        assertArrayEquals(key, (byte[]) get.invoke(null, "1.2.68", digest));
        assertNull(get.invoke(null, "1.2.69", digest));
        assertNull(get.invoke(null, "1.2.68", "b".repeat(64)));
    }
}
