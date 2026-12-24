package cn.oleda.find.secure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

/**
 * 会话签名互操作:canonical 串必须与服务端 SessionSigner.signSession / 客户端 SecureSession 逐字一致。
 * 2026-09-19 已在真实服务器上实测(公网 200 + 验签通过 + 水印 ±0.4‰),这里把格式钉进回归。
 */
class SecureSessionTest {
    @Test
    void serverAuthHarnessOnlyChangesTheSingleplayerEnvironmentGuard() {
        assertTrue(SecureSession.sessionEnvironmentAllowed(false, false));
        assertFalse(SecureSession.sessionEnvironmentAllowed(true, false));
        assertTrue(SecureSession.sessionEnvironmentAllowed(true, true));
    }

    @Test void validSessionWithoutOptionalParametersActivatesWithLocalDefaults() throws Exception {
        var payload = new JsonObject();
        long until = System.currentTimeMillis() + 60_000;
        payload.addProperty("leaseUntil", until);
        var key = new JsonObject();
        key.addProperty("k", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        key.addProperty("ver", 1);
        payload.add("dataKey", key);
        var method = SecureSession.class.getDeclaredMethod("applyPayload", JsonObject.class, String.class);
        method.setAccessible(true);
        try {
            SecureSession.applyForTest(null, 0, 0, null);
            method.invoke(null, payload, "AuditPlayer");
            assertTrue(SecureSession.hasSession(), "params must not gate a valid session");
            assertTrue(cn.oleda.find.localflight.FlightParams.current()
                    == cn.oleda.find.localflight.FlightParams.defaults());
            payload.add("params", com.google.gson.JsonNull.INSTANCE);
            method.invoke(null, payload, "AuditPlayer");
            assertTrue(SecureSession.hasSession());
        } finally { SecureSession.applyForTest(null, 0, 0, null); }
    }

    private static JsonObject sampleEnvelope() {
        JsonObject env = new JsonObject();
        env.addProperty("v", 1);
        env.addProperty("ts", 1758234000000L);
        env.addProperty("iv", "AAECAwQFBgcICQoL");
        env.addProperty("ct", "q83vEjRWeJq83vEjRWeJq83v");
        return env;
    }

    @Test
    void canonicalMatchesServerContract() {
        // 服务端: `oleda-session-v1|${kid}|${v}|${ts}|${iv}|${ct}`
        assertEquals("oleda-session-v1|85f3f4820cf12157|1|1758234000000|AAECAwQFBgcICQoL|q83vEjRWeJq83vEjRWeJq83v",
                SecureSession.canonical(sampleEnvelope(), "85f3f4820cf12157"));
    }

    @Test
    void ed25519RoundTripAndKidBinding() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("Ed25519");
        KeyPair pair = gen.generateKeyPair();
        JsonObject env = sampleEnvelope();
        String canonical = SecureSession.canonical(env, "testkid");
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(canonical.getBytes(StandardCharsets.UTF_8));
        String sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());

        assertTrue(SecureSession.verifySigned(pair.getPublic(), env, sigB64, "testkid"));
        // kid 是签名域的一部分:换 kid 必须验不过(防跨用户重放)
        assertFalse(SecureSession.verifySigned(pair.getPublic(), env, sigB64, "otherkid"));
        // 篡改任一字段(ts)必须验不过
        JsonObject tampered = sampleEnvelope();
        tampered.addProperty("ts", 1758234000001L);
        assertFalse(SecureSession.verifySigned(pair.getPublic(), tampered, sigB64, "testkid"));
    }

    @Test
    void embeddedPublicKeyParses() throws Exception {
        try (var in = SecureSessionTest.class.getResourceAsStream("/assets/oleda/session_pub.txt")) {
            assertNotNull(in, "内置 session_pub.txt 缺失 —— 构建前必须写入部署公钥");
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            String b64 = null;
            for (String line : text.split("\\R")) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#")) {
                    b64 = t;
                    break;
                }
            }
            assertNotNull(b64, "session_pub.txt 没有数据行");
            var key = KeyFactory.getInstance("Ed25519")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(b64)));
            assertTrue(key.getAlgorithm().contains("Ed"), "公钥算法应为 EdDSA 系: " + key.getAlgorithm());
        }
    }

    @Test
    void externalSessionPublicKeyCannotOverrideTheBuildKey() throws Exception {
        Path fake = Files.createTempFile("session_pub", ".txt");
        Files.writeString(fake, Base64.getEncoder().encodeToString(new byte[32]),
                StandardCharsets.UTF_8);
        String embedded;
        try (var in = SecureSessionTest.class.getResourceAsStream("/assets/oleda/session_pub.txt")) {
            assertNotNull(in);
            embedded = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String expected = embedded.lines().map(String::trim)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .findFirst().orElseThrow();
        assertEquals(expected, SecureSession.readTrustedPublicKeyText(fake),
                "外部文件不得覆盖 jar 内置公钥");
    }

    @Test
    void invalidOrMissingPublicKeyNeverDecodesAsTrusted() {
        assertFalse(SecureSession.decodeTrustedPublicKey(null).isPresent());
        assertFalse(SecureSession.decodeTrustedPublicKey("not-base64").isPresent());
        assertFalse(SecureSession.decodeTrustedPublicKey("AAAA").isPresent());
    }

    @Test
    void responsesFailClosedWhenTrustedPublicKeyIsUnavailable() throws Exception {
        var state = SecureSession.class.getDeclaredField("publicKeyState");
        state.setAccessible(true);
        Object previous = state.get(null);
        var openSigned = SecureSession.class.getDeclaredMethod(
                "openSigned", String.class, String.class, long.class);
        openSigned.setAccessible(true);
        try {
            state.set(null, "不可用");
            assertNull(openSigned.invoke(null, "{}", "not-a-session-key", 60_000L));
        } finally {
            state.set(null, previous);
        }
    }

    /**
     * 私聊挑战:识别格式 + 名单过滤 + 吞掉语义(与服务端私信文案/码表逐字对齐的回归)。
     * 回传本身在此环境必然早退(无 config/player),只钉识别与吞掉行为。
     */
    @Test
    void verifyWhisperRecognizesFormatAndKnownSendersThenSwallows() {
        SecureSession.setBotNamesForTest(new String[]{"OlelaNK", "OlelaNK2", "OlelaNK3", "OlelaNK4"});
        // 系统聊天路径:发送者名字在文本里(本服私聊走这条)→ 吞掉
        assertTrue(SecureSession.onVerifyWhisper("OlelaNK 悄悄地对你说: 正在校验服务器 bot1 3F7K2M9Q"));
        // 非名单发送者的同格式消息 → 不吞(防他人伪造骚扰/误吞正常聊天)
        assertFalse(SecureSession.onVerifyWhisper("路人甲 悄悄地对你说: 正在校验服务器 bot1 3F7K2M9Q"));
        // 名单内但不含校验格式 → 放行(正常聊天不受影响)
        assertFalse(SecureSession.onVerifyWhisper("OlelaNK: 大家好"));
        // enroll 绑定码格式不受影响(仍走既有抓码链)
        assertFalse(SecureSession.onVerifyWhisper("OlelaNK 悄悄地对你说: 正在注册服务器 W4C6J6ES"));
        // 玩家/伪装聊天路径:发送者以参数给出
        assertTrue(SecureSession.onVerifyWhisper("正在校验服务器 bot2 ABCDEFGH", "OlelaNK2"));
        assertFalse(SecureSession.onVerifyWhisper("正在校验服务器 bot2 ABCDEFGH", "SomeGuy"));
        // 码字符集:含 I/O 或长度不符 → 不吞
        assertFalse(SecureSession.onVerifyWhisper("OlelaNK 悄悄地对你说: 正在校验服务器 bot1 IOIOIOIO"));
    }

    @Test
    void verifyWhisperAcceptsWhenRosterNotYetDelivered() {
        // 名单未送达(进服最初几秒,密钥包还没回来):按格式先收,终审在服务器
        SecureSession.setBotNamesForTest(new String[0]);
        assertTrue(SecureSession.onVerifyWhisper("某人 悄悄地对你说: 正在校验服务器 bot1 23456789"));
    }
}
