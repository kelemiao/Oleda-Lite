package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

/** 快速到达加密信封（AES-GCM + HMAC）与服务端兼容性回归。 */
class FastArrivalCryptoTest {

    private static final String TOKEN = "olela-fast-arrival-local-v1";
    private static final String AAD = "POST /v1/fast-arrivals";

    private static JsonObject payload() {
        JsonObject o = new JsonObject();
        o.addProperty("player", "Alice");
        o.addProperty("x", 10);
        o.addProperty("z", -20);
        o.addProperty("dimension", "overworld");
        return o;
    }

    @Test
    void roundTripsPlaintextAndDoesNotLeakFields() throws Exception {
        JsonObject envelope = FastArrivalCrypto.seal(payload(), TOKEN, AAD);
        String raw = envelope.toString();
        assertFalse(raw.contains("Alice"));
        assertFalse(raw.contains("olela-fast-arrival"));
        JsonObject opened = FastArrivalCrypto.open(envelope, TOKEN, AAD);
        assertEquals("Alice", opened.get("player").getAsString());
        assertEquals(10, opened.get("x").getAsInt());
        assertEquals(-20, opened.get("z").getAsInt());
        assertEquals("overworld", opened.get("dimension").getAsString());
    }

    @Test
    void rejectsTamperedCiphertext() throws Exception {
        JsonObject envelope = FastArrivalCrypto.seal(payload(), TOKEN, AAD);
        String ct = envelope.get("ct").getAsString();
        envelope.addProperty("ct", ct.substring(0, ct.length() - 4) + "AAAA");
        assertThrows(RuntimeException.class, () -> FastArrivalCrypto.open(envelope, TOKEN, AAD));
    }

    @Test
    void rejectsWrongToken() throws Exception {
        JsonObject envelope = FastArrivalCrypto.seal(payload(), TOKEN, AAD);
        assertThrows(RuntimeException.class, () -> FastArrivalCrypto.open(envelope, "wrong-token", AAD));
    }

    @Test
    void bindsEnvelopeToEndpointAad() throws Exception {
        JsonObject envelope = FastArrivalCrypto.seal(payload(), TOKEN, "POST /v1/fast-arrivals");
        assertThrows(RuntimeException.class,
                () -> FastArrivalCrypto.open(envelope, TOKEN, "POST /v1/fast-arrivals/decision"));
    }

    @Test
    void staleEnvelopeIsRejected() throws Exception {
        JsonObject envelope = FastArrivalCrypto.seal(payload(), TOKEN, AAD);
        envelope.addProperty("ts", envelope.get("ts").getAsLong() - 120_000L);
        // 改 ts 后签名一定也失效，但必须被归类为非法（签名错误或时间戳错误都拒绝）
        assertThrows(RuntimeException.class, () -> FastArrivalCrypto.open(envelope, TOKEN, AAD));
    }

    @Test
    void delayedWaypointEnvelopeUsesExplicitLongWindowOnly() throws Exception {
        JsonObject envelope = FastArrivalCrypto.seal(payload(), TOKEN, AAD);
        long delayedTs = System.currentTimeMillis() - 120_000L;
        envelope.addProperty("ts", delayedTs);
        envelope.addProperty("sig", signEnvelope(envelope, TOKEN));

        assertThrows(RuntimeException.class, () -> FastArrivalCrypto.open(envelope, TOKEN, AAD));
        JsonObject opened = FastArrivalCrypto.open(envelope, TOKEN, AAD, 10 * 60_000L);
        assertEquals("Alice", opened.get("player").getAsString());
    }

    @Test
    void sealUsesUniqueIvPerRequest() throws Exception {
        JsonObject a = FastArrivalCrypto.seal(payload(), TOKEN, AAD);
        JsonObject b = FastArrivalCrypto.seal(payload(), TOKEN, AAD);
        assertTrue(!a.get("iv").getAsString().equals(b.get("iv").getAsString()));
        assertTrue(!a.get("ct").getAsString().equals(b.get("ct").getAsString()));
    }

    private static String signEnvelope(JsonObject envelope, String token) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-512");
        byte[] keys = digest.digest(("xfind-fast-arrival-v1|" + token).getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(keys, 32, 32, "HmacSHA256"));
        String data = "v=" + envelope.get("v").getAsInt()
                + "|ts=" + envelope.get("ts").getAsLong()
                + "|iv=" + envelope.get("iv").getAsString()
                + "|ct=" + envelope.get("ct").getAsString();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }
}
