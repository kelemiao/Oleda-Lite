package cn.oleda.find.secure;

import cn.oleda.find.FastArrivalCrypto;
import cn.oleda.find.FastArrivalKeyManager;
import com.google.gson.JsonObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SessionPresenceProtocolTest {
    private static final String KID = "presence-kid";
    private static final String KEY = "authenticated-identity-key";
    private static final String PLAYER = "PresencePlayer";
    private static final String SESSION = "abcdefghijklmnopqrstuv";
    private KeyPair pair;
    private Object oldPub, oldKid, oldKey;

    @BeforeEach void setUp() throws Exception {
        oldPub = field(SecureSession.class, "publicKeyState").get(null);
        oldKid = field(FastArrivalKeyManager.class, "kid").get(null);
        oldKey = field(FastArrivalKeyManager.class, "key").get(null);
        SecureSession.clear("presence fixture");
        pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        field(SecureSession.class, "publicKeyState").set(null, pair.getPublic());
        field(FastArrivalKeyManager.class, "kid").set(null, KID);
        field(FastArrivalKeyManager.class, "key").set(null, KEY);
    }

    @AfterEach void tearDown() throws Exception {
        SecureSession.clear("presence fixture cleanup");
        field(SecureSession.class, "publicKeyState").set(null, oldPub);
        field(FastArrivalKeyManager.class, "kid").set(null, oldKid);
        field(FastArrivalKeyManager.class, "key").set(null, oldKey);
    }

    @Test void signedLegacyOneShotCannotAuthorizeResources() throws Exception {
        JsonObject legacy = authorized();
        legacy.remove("v");
        legacy.remove("sessionId");
        bootstrap(legacy);
        assertFalse(SecureSession.hasSession(), "bootstrap must never install a data key");
        assertNull(SecureSession.releaseKeyFor("1.2.70", "a".repeat(64)));
    }

    @Test void waitingBootstrapArmsWithoutDataOrRegistrationAndRejectsEmbeddedSecrets() throws Exception {
        bootstrap(waiting());
        assertTrue(field(SecureSession.class, "armed").getBoolean(null));
        assertFalse(SecureSession.hasSession());
        assertFalse(SecureSession.isRegistered(), "waiting is not data authorization");
        JsonObject secrets = waiting();
        secrets.add("dataKey", authorized().get("dataKey"));
        SecureSession.clear("restart fixture");
        bootstrap(secrets);
        assertFalse(field(SecureSession.class, "armed").getBoolean(null));
        assertFalse(SecureSession.hasSession());
    }

    @Test void staleBootstrapCannotArmAfterIdentityChanges() throws Exception {
        String response = signed(waiting(), KEY);
        field(FastArrivalKeyManager.class, "key").set(null, "replacement-key");
        invokeBootstrap(response, SecureSession.resourceConnection(), KEY);
        assertFalse(field(SecureSession.class, "armed").getBoolean(null));
        assertFalse(SecureSession.hasSession());
    }

    @Test void waitingBootstrapRejectsInvalidIdentityVersionOrAttemptId() throws Exception {
        for (String name : new String[]{"v", "phase", "kid", "player", "sessionId"}) {
            JsonObject invalid = waiting();
            invalid.remove(name);
            bootstrap(invalid);
            assertFalse(field(SecureSession.class, "armed").getBoolean(null), name);
        }
        JsonObject invalid = waiting();
        invalid.addProperty("sessionId", "too-short");
        bootstrap(invalid);
        assertFalse(field(SecureSession.class, "armed").getBoolean(null));
    }

    @Test void requestSealingIncludesLatestRawSnapshotWithoutMutatingPayloadOrLeakingToOtherAad() throws Exception {
        capture(541.25f, -20.5f);
        bootstrap(waiting());
        JsonObject input = new JsonObject();
        input.addProperty("player", PLAYER);
        JsonObject request = roundTrip(input, KEY, "POST /v1/fast-arrivals/session/claim");
        assertEquals(SESSION, request.get("sessionId").getAsString());
        assertEquals(-178.75, request.getAsJsonObject("view").get("yaw").getAsDouble());
        assertEquals(-20.5, request.getAsJsonObject("view").get("pitch").getAsDouble());
        assertEquals(1, request.getAsJsonObject("view").get("seq").getAsLong());
        assertFalse(input.has("view"));
        assertFalse(input.has("sessionId"));
        for (String aad : new String[]{"resp", "arbitrary-test", "POST /v1/fast-arrivals/enroll",
                "POST /v1/fast-arrivals/confirm", "POST /v1/fast-arrivals-foreign"}) {
            JsonObject ignored = roundTrip(input, KEY, aad);
            assertFalse(ignored.has("view"), aad);
            assertFalse(ignored.has("sessionId"), aad);
        }
        JsonObject baseline = roundTrip(input, KEY, "POST /v1/fast-arrivals/session");
        assertTrue(baseline.has("view"));
        assertEquals(SESSION, baseline.get("sessionId").getAsString(), "renewal binds to the retained attempt");
        assertFalse(roundTrip(input, KEY, "POST /v1/fast-arrivals/session/attest").has("sessionId"));
        assertFalse(roundTrip(input, "another-identity", "POST /v1/fast-arrivals/session/claim")
                .has("sessionId"));
        field(FastArrivalKeyManager.class, "key").set(null, "replacement-key");
        assertFalse(roundTrip(input, KEY, "POST /v1/fast-arrivals/session/claim").has("sessionId"));
        SecureSession.clear("new connection");
        assertFalse(roundTrip(input, KEY, "POST /v1/fast-arrivals/session").has("sessionId"));
    }

    @Test void observationsAdvanceOnUnchangedTicksAndRejectNonfiniteViewsAndClearOnDisconnect() throws Exception {
        capture(180f, 120f);
        JsonObject first = roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/state");
        assertEquals(-180, first.getAsJsonObject("view").get("yaw").getAsDouble());
        assertEquals(90, first.getAsJsonObject("view").get("pitch").getAsDouble());
        capture(180f, 120f);
        JsonObject second = roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/state");
        assertEquals(2, second.getAsJsonObject("view").get("seq").getAsLong());
        capture(Float.NaN, 0f);
        assertFalse(roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/state").has("view"));
        capture(0f, Float.POSITIVE_INFINITY);
        assertFalse(roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/state").has("view"));
        capture(0f, 0f);
        SecureSession.clear("disconnect");
        assertFalse(roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/state").has("view"));
    }

    @Test void sequenceStaysWithinTheExactJsonIntegerRange() throws Exception {
        capture(0f, 0f);
        Class<?> type = Class.forName("cn.oleda.find.secure.SessionObservations");
        field(type, "sequence").setLong(null, 9_007_199_254_740_990L);
        capture(0f, 0f);
        capture(0f, 0f);
        JsonObject request = roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/state");
        assertEquals(9_007_199_254_740_991L, request.getAsJsonObject("view").get("seq").getAsLong());
    }

    @Test void identitySealedClaimAuthorizesOnlyItsCurrentWaitingSession() throws Exception {
        bootstrap(waiting());
        int generation = SecureSession.resourceConnection();
        JsonObject wrongSession = authorized();
        wrongSession.addProperty("sessionId", "vvvvvvvvvvvvvvvvvvvvvv");
        claim(signed(wrongSession, KEY), generation, KEY);
        assertFalse(SecureSession.hasSession());
        bootstrap(waiting());
        claim(signed(authorized(), KEY), SecureSession.resourceConnection(), KEY);
        assertTrue(SecureSession.hasSession());
        assertFalse(field(SecureSession.class, "armed").getBoolean(null));
        assertEquals(SESSION, roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/state")
                .get("sessionId").getAsString(), "presence id survives a successful claim");
    }

    @Test void staleIdentityOrGenerationCannotApplyAClaim() throws Exception {
        bootstrap(waiting());
        int generation = SecureSession.resourceConnection();
        String response = signed(authorized(), KEY);
        field(FastArrivalKeyManager.class, "key").set(null, "replacement-key");
        claim(response, generation, KEY);
        assertFalse(SecureSession.hasSession());
        field(FastArrivalKeyManager.class, "key").set(null, KEY);
        SecureSession.clear("disconnected");
        claim(response, generation, KEY);
        assertFalse(SecureSession.hasSession());
        assertFalse(field(SecureSession.class, "armed").getBoolean(null));
    }

    @Test void claimCannotUseAPreissuedSessionKeyOrAnUnsignedEnvelope() throws Exception {
        bootstrap(waiting());
        claim(signed(authorized(), "preissued-session-key"), SecureSession.resourceConnection(), KEY);
        assertFalse(SecureSession.hasSession());
        bootstrap(waiting());
        JsonObject unsigned = FastArrivalCrypto.seal(authorized(), KEY, "resp");
        claim(unsigned.toString(), SecureSession.resourceConnection(), KEY);
        assertFalse(SecureSession.hasSession());
    }

    @Test void pendingPresenceDoesNotRevokeAnAlreadyAuthorizedConnection() throws Exception {
        capture(15f, 20f);
        bootstrap(waiting());
        claim(signed(authorized(), KEY), SecureSession.resourceConnection(), KEY);
        byte[] key = SecureSession.dataKey();
        assertNotNull(key);
        int generation = SecureSession.resourceConnection();
        presence(425, "{}", generation, KEY);
        assertTrue(SecureSession.hasSession(), "a transient presence response cannot relock a passed connection");
        assertSame(key, SecureSession.dataKey());
        assertEquals(generation, SecureSession.resourceConnection());
        assertEquals(KEY, FastArrivalKeyManager.currentKey());
        JsonObject next = roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/session/presence");
        assertTrue(next.has("view"), "view telemetry may continue without restarting human proof");
        assertTrue(next.has("sessionId"));
    }

    @Test void missingServerSessionStillRearmsWithoutKeepingTheOldLease() throws Exception {
        bootstrap(waiting());
        claim(signed(authorized(), KEY), SecureSession.resourceConnection(), KEY);
        int generation = SecureSession.resourceConnection();
        presence(409, "{}", generation, KEY);
        assertFalse(SecureSession.hasSession(), "a missing server session is distinct from a transient pending result");
        assertTrue(SecureSession.resourceConnection() > generation);
        assertEquals(KEY, FastArrivalKeyManager.currentKey());
        JsonObject next = roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/session");
        assertFalse(next.has("sessionId"));
    }

    @Test void presenceStartsAtThirtySecondsAndNeverRunsWhileWaiting() throws Exception {
        bootstrap(waiting());
        assertFalse(presenceDue(System.currentTimeMillis() + 30_000L));
        long started = System.currentTimeMillis();
        claim(signed(authorized(), KEY), SecureSession.resourceConnection(), KEY);
        long finished = System.currentTimeMillis();
        assertFalse(presenceDue(started + 29_999L));
        assertTrue(presenceDue(finished + 30_000L));
        field(SecureSession.class, "armed").setBoolean(null, true);
        assertFalse(presenceDue(finished + 30_000L));
        field(SecureSession.class, "armed").setBoolean(null, false);
        field(SecureSession.class, "leaseUntil").setLong(null, finished + 20_000L);
        assertFalse(presenceDue(finished + 30_000L));
        SecureSession.clear("disconnect");
        assertFalse(presenceDue(finished + 30_000L));
    }

    private static boolean presenceDue(long now) throws Exception {
        return (boolean) method("presenceDue", long.class).invoke(null, now);
    }

    @Test void presenceRequiresSignedExactSessionBindingAndDropsStaleRevocation() throws Exception {
        bootstrap(waiting());
        claim(signed(authorized(), KEY), SecureSession.resourceConnection(), KEY);
        int generation = SecureSession.resourceConnection();
        JsonObject accepted = waiting();
        accepted.remove("phase");
        accepted.addProperty("ok", true);
        accepted.addProperty("authorized", true);
        presence(200, signed(accepted, KEY), generation, KEY);
        assertTrue(SecureSession.hasSession());
        accepted.addProperty("player", "WrongPlayer");
        presence(200, signed(accepted, KEY), generation, KEY);
        assertFalse(SecureSession.hasSession(), "mismatched signed success must fail closed");
        bootstrap(waiting());
        claim(signed(authorized(), KEY), SecureSession.resourceConnection(), KEY);
        presence(409, "{}", generation, KEY);
        assertTrue(SecureSession.hasSession(), "stale response must not revoke a later session");
        field(FastArrivalKeyManager.class, "key").set(null, "replacement-key");
        presence(425, "{}", SecureSession.resourceConnection(), KEY);
        assertTrue(SecureSession.hasSession(), "stale identity response must not modify authorization");
    }

    @Test void clientSignalsRecognizeOnlyCanonicalTrustedProtocolMessagesAndCannotAuthorize() throws Exception {
        SecureSession.setBotNamesForTest(new String[]{"OlelaNK"});
        Method receiver = method("onClientSignalWhisper", String.class, String.class);
        assertTrue((boolean) receiver.invoke(null,
                "OlelaNK 悄悄地对你说: 正在检测客户端 abcdefghijklmnopqrstuv", null));
        assertTrue((boolean) receiver.invoke(null, "正在检测客户端 abcdefghijklmnopqrstuv", "OlelaNK"));
        assertTrue((boolean) receiver.invoke(null,
                "OlelaNK 悄悄地对你说: 正在同步飞行任务 12345678-1234-1234-1234-123456789abc", null));
        for (String text : new String[]{
                "路人 悄悄地对你说: 正在检测客户端 abcdefghijklmnopqrstuv",
                "OlelaNK: 今天聊一下 正在检测客户端 abcdefghijklmnopqrstuv",
                "OlelaNK 悄悄地对你说: 正在检测客户端 short",
                "OlelaNK 悄悄地对你说: 正在检测客户端 abcdefghijklmnopqrstuv trailing",
                "OlelaNK 悄悄地对你说: 正在同步飞行任务 1-1-1-1-1"}) {
            assertFalse((boolean) receiver.invoke(null, text, null), text);
        }
        assertFalse((boolean) receiver.invoke(null, "正在检测客户端 abcdefghijklmnopqrstuv", "OtherPlayer"));
        assertFalse(SecureSession.hasSession());
        assertFalse(field(SecureSession.class, "armed").getBoolean(null));
    }

    @Test void arrowWhispersBindCanonicalSenderAndCurrentRecipient() throws Exception {
        Method parse = null;
        try { parse = Class.forName("cn.oleda.find.secure.ClientConnectionSignals").getDeclaredMethod("parse",
                String.class, String.class, String[].class, String.class); }
        catch (NoSuchMethodException ignored) {}
        assertNotNull(parse, "custom server whispers must validate their current recipient");
        parse.setAccessible(true);
        String[] bots = {"OlelaNK"};
        for (String arrow : new String[]{"➥", "→"}) {
            String text = "[OlelaNK " + arrow + " PresencePlayer] 正在检测客户端 abcdefghijklmnopqrstuv";
            assertNotNull(parse.invoke(null, text, null, bots, PLAYER));
            assertNotNull(parse.invoke(null, text, "OlelaNK", bots, PLAYER));
            assertNull(parse.invoke(null, text, "OtherPlayer", bots, PLAYER));
            assertNull(parse.invoke(null, text, null, bots, "OtherRecipient"));
            assertNull(parse.invoke(null, "[OtherPlayer " + arrow + " PresencePlayer] 正在检测客户端 abcdefghijklmnopqrstuv",
                    null, bots, PLAYER));
            assertNotNull(parse.invoke(null,
                    "[OlelaNK " + arrow + " PresencePlayer] 正在同步飞行任务 12345678-1234-1234-1234-123456789abc",
                    null, bots, PLAYER));
        }
        assertNull(parse.invoke(null, "[FakeOlelaNK ➥ PresencePlayer] 正在检测客户端 abcdefghijklmnopqrstuv",
                null, bots, PLAYER));
        assertNull(parse.invoke(null, "[OlelaNK ➥ PresencePlayer] 聊天内容 正在检测客户端 abcdefghijklmnopqrstuv",
                null, bots, PLAYER));
    }

    @Test void detectionInboxKeepsOnlyTheLatestNonceForFifteenSecondsAndSendsItOnce() throws Exception {
        Class<?> type = null;
        try { type = Class.forName("cn.oleda.find.secure.ClientConnectionSignals"); }
        catch (ClassNotFoundException ignored) {}
        assertNotNull(type, "bounded client detection inbox is required");
        var constructor = type.getDeclaredConstructor(); constructor.setAccessible(true);
        Object inbox = constructor.newInstance();
        Method offer = type.getDeclaredMethod("offer", String.class, String.class, String.class, long.class);
        Method take = type.getDeclaredMethod("take", String.class, String.class, boolean.class, long.class);
        offer.setAccessible(true); take.setAccessible(true);
        offer.invoke(inbox, "abcdefghijklmnopqrstuv", PLAYER, "fixture-uuid", 1_000L);
        assertNull(take.invoke(inbox, PLAYER, "fixture-uuid", false, 2_000L));
        offer.invoke(inbox, "vvvvvvvvvvvvvvvvvvvvvv", PLAYER, "fixture-uuid", 2_000L);
        assertEquals("vvvvvvvvvvvvvvvvvvvvvv", take.invoke(inbox, PLAYER, "fixture-uuid", true, 3_000L));
        assertNull(take.invoke(inbox, PLAYER, "fixture-uuid", true, 3_001L));
        offer.invoke(inbox, "vvvvvvvvvvvvvvvvvvvvvv", PLAYER, "fixture-uuid", 3_002L);
        assertNull(take.invoke(inbox, PLAYER, "fixture-uuid", true, 3_003L));
        offer.invoke(inbox, "abcdefghijklmnopqrstuv", PLAYER, "fixture-uuid", 4_000L);
        assertNull(take.invoke(inbox, PLAYER, "fixture-uuid", true, 19_000L));
        offer.invoke(inbox, "abcdefghijklmnopqrstuv", PLAYER, "fixture-uuid", 20_000L);
        assertNull(take.invoke(inbox, "OtherPlayer", "different-uuid", true, 20_001L));
        assertNull(take.invoke(inbox, PLAYER, "fixture-uuid", true, 20_002L));
    }

    @Test void firstEnrollmentPreservesThePendingNonceWhileClearingPriorObservations() throws Exception {
        Object inbox = field(SecureSession.class, "CONNECTION_SIGNALS").get(null);
        Method offer = inbox.getClass().getDeclaredMethod("offer", String.class, String.class, String.class, long.class);
        Method take = inbox.getClass().getDeclaredMethod("take", String.class, String.class, boolean.class, long.class);
        offer.setAccessible(true); take.setAccessible(true);
        long now = System.currentTimeMillis();
        offer.invoke(inbox, "abcdefghijklmnopqrstuv", PLAYER, "fixture-uuid", now);
        capture(10f, 20f);
        SecureSession.onKeyReady();
        assertFalse(roundTrip(new JsonObject(), KEY, "POST /v1/fast-arrivals/session").has("view"));
        assertEquals("abcdefghijklmnopqrstuv", take.invoke(inbox, PLAYER, "fixture-uuid", true, now + 1));
    }

    private static void claim(String response, int generation, String key) throws Exception {
        Method method = method("claimApply", String.class, String.class, String.class, String.class,
                String.class, int.class);
        method.invoke(null, response, PLAYER, KID, key, SESSION, generation);
    }

    private static void presence(int status, String response, int generation, String key) throws Exception {
        Method method = method("handlePresenceResponse", int.class, String.class, String.class, int.class,
                String.class, String.class, String.class);
        method.invoke(null, status, response, PLAYER, generation, KID, key, SESSION);
    }

    private static Method method(String name, Class<?>... parameters) throws Exception {
        Method method = null;
        try { method = SecureSession.class.getDeclaredMethod(name, parameters); }
        catch (NoSuchMethodException ignored) {}
        assertNotNull(method, "server-authoritative " + name + " handler is required");
        method.setAccessible(true);
        return method;
    }

    private void bootstrap(JsonObject payload) throws Exception {
        invokeBootstrap(signed(payload, KEY), SecureSession.resourceConnection(), KEY);
    }

    private static void invokeBootstrap(String response, int generation, String key) throws Exception {
        Method method = SecureSession.class.getDeclaredMethod("handleBootstrap", String.class, String.class,
                int.class, String.class);
        method.setAccessible(true);
        method.invoke(null, response, PLAYER, generation, key);
    }

    private static void capture(float yaw, float pitch) throws Exception {
        Class<?> observations = null;
        try { observations = Class.forName("cn.oleda.find.secure.SessionObservations"); }
        catch (ClassNotFoundException ignored) {}
        assertNotNull(observations, "latest raw server-authorization observations are required");
        Method capture = observations.getDeclaredMethod("capture", float.class, float.class);
        capture.setAccessible(true);
        capture.invoke(null, yaw, pitch);
    }

    private String signed(JsonObject payload, String key) throws Exception {
        JsonObject envelope = FastArrivalCrypto.seal(payload, key, "resp");
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(SecureSession.canonical(envelope, KID).getBytes(StandardCharsets.UTF_8));
        envelope.addProperty("s", Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()));
        return envelope.toString();
    }

    private static JsonObject roundTrip(JsonObject input, String key, String aad) {
        return FastArrivalCrypto.open(FastArrivalCrypto.seal(input, key, aad), key, aad);
    }

    private static JsonObject waiting() {
        JsonObject payload = new JsonObject();
        payload.addProperty("v", 3);
        payload.addProperty("phase", "waiting");
        payload.addProperty("kid", KID);
        payload.addProperty("player", PLAYER);
        payload.addProperty("sessionId", SESSION);
        payload.add("verifyBots", new com.google.gson.JsonArray());
        return payload;
    }

    private static JsonObject authorized() {
        JsonObject payload = waiting();
        payload.remove("phase");
        payload.addProperty("leaseUntil", System.currentTimeMillis() + 600_000L);
        JsonObject data = new JsonObject();
        data.addProperty("k", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        data.addProperty("ver", 1);
        payload.add("dataKey", data);
        return payload;
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
