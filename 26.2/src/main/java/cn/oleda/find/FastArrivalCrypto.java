package cn.oleda.find;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 快速到达 API ↔ mod 加密信封（与服务端 fastArrivalCrypto.ts 严格对齐）。
 *
 * <p>威胁模型：同机嗅探/篡改/重放。安全与效率并重：
 * AES-256-GCM（认证加密，硬件加速）+ HMAC-SHA256（先验签后解密）+
 * 12B 随机 IV 兼防重放 nonce + AAD 绑定端点路径 + 时间戳 60s 窗口。
 * token 不再在网络上传输，仅作为本地密钥派生源。</p>
 */
public final class FastArrivalCrypto {
    private static final int VERSION = 1;
    private static final long TS_WINDOW_MS = 60_000L;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private FastArrivalCrypto() {
    }

    /** 加密任意 JSON 对象为信封（AAD 为端点路径，与服务端一致）。 */
    public static JsonObject seal(JsonObject payload, String token, String aad) {
        try {
            payload = cn.oleda.find.secure.SessionObservations.forRequest(payload, token, aad);
            byte[] keys = derive(token);
            long ts = System.currentTimeMillis();
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(keys, 0, 32, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] ct = cipher.doFinal(payload.toString().getBytes(StandardCharsets.UTF_8));
            String ivB = B64.encodeToString(iv);
            String ctB = B64.encodeToString(ct);
            JsonObject out = new JsonObject();
            out.addProperty("v", VERSION);
            out.addProperty("ts", ts);
            out.addProperty("iv", ivB);
            out.addProperty("ct", ctB);
            out.addProperty("sig", B64.encodeToString(sign(keys, VERSION, ts, ivB, ctB)));
            return out;
        } catch (Exception e) {
            throw new IllegalArgumentException("seal_failed", e);
        }
    }

    /** 解密服务端信封（服务端已做防重放/时钟校验，客户端只需验签+解密）。 */
    public static JsonObject open(JsonObject envelope, String token, String aad) {
        return open(envelope, token, aad, TS_WINDOW_MS);
    }

    /**
     * Open a response with an endpoint-specific timestamp window.
     * Waypoint packages can take substantially longer to assemble than a normal
     * session response, so their response envelope is allowed a bounded longer
     * lifetime without weakening the default window for other endpoints.
     */
    public static JsonObject open(JsonObject envelope, String token, String aad, long maxAgeMs) {
        try {
            if (envelope == null || !envelope.has("v") || envelope.get("v").getAsInt() != VERSION
                    || !envelope.has("ts") || !envelope.has("iv")
                    || !envelope.has("ct") || !envelope.has("sig")) {
                throw new IllegalArgumentException("bad_envelope");
            }
            long ts = envelope.get("ts").getAsLong();
            if (maxAgeMs < 0L || Math.abs(System.currentTimeMillis() - ts) > maxAgeMs) {
                throw new IllegalArgumentException("stale_ts");
            }
            byte[] keys = derive(token);
            String ivB = envelope.get("iv").getAsString();
            String ctB = envelope.get("ct").getAsString();
            byte[] expected = sign(keys, VERSION, ts, ivB, ctB);
            byte[] given = B64D.decode(envelope.get("sig").getAsString());
            if (!MessageDigest.isEqual(expected, given)) {
                throw new IllegalArgumentException("bad_signature");
            }
            byte[] iv = B64D.decode(ivB);
            byte[] ct = B64D.decode(ctB);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(keys, 0, 32, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(ct);
            return JsonParser.parseString(new String(plain, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalArgumentException("open_failed", e);
        }
    }

    /** SHA-512(token) → 前 32B AES 密钥、后 32B HMAC 密钥（与服务端 deriveKeys 对齐）。 */
    private static byte[] derive(String token) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            return md.digest(("xfind-fast-arrival-v1|" + token).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalArgumentException("derive_failed", e);
        }
    }

    private static byte[] sign(byte[] keys, int v, long ts, String iv, String ct) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keys, 32, 32, "HmacSHA256"));
            String data = "v=" + v + "|ts=" + ts + "|iv=" + iv + "|ct=" + ct;
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalArgumentException("sign_failed", e);
        }
    }
}
