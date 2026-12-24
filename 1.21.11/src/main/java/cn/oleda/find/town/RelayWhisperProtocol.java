package cn.oleda.find.town;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Compact, player-key-encrypted Bot relay protocol carried in one private message.
 * The complete wire text stays below 128 characters and contains no readable point,
 * player, or target data.
 */
public final class RelayWhisperProtocol {
    public static final String REQUEST_PREFIX = "OLR1.";
    public static final String DIRECT_REQUEST_PREFIX = "OLR2.";
    public static final String ACK_PREFIX = "OLA1.";
    public static final int MAX_WIRE_CHARS = 128;

    private static final byte[] REQUEST_MAGIC = ascii("ORQ1");
    private static final byte[] DIRECT_REQUEST_MAGIC = ascii("ORQ2");
    private static final byte[] ACK_MAGIC = ascii("OAK1");
    private static final String KEY_DOMAIN = "olela-relay-msg-key-v1|";
    private static final String AAD_DOMAIN = "olela-relay-msg-v1|";
    private static final long DIRECT_REQUEST_TTL_MS = 20_000L;
    private static final int DIRECT_REQUEST_PLAIN_BYTES = 56;
    private static final int INVALID_COORDINATE = Integer.MIN_VALUE;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    public record Ack(String permit, String nonce, boolean ok, String botId, boolean retryable) {
    }

    record DirectRequest(String permit, String nonce, long timestamp,
                         double targetX, double targetZ, int targetDimension,
                         double originX, double originZ, int originDimension) {
    }

    private RelayWhisperProtocol() {
    }

    public static String buildRequest(String player, String playerKey, String permit,
                                      String nonce, String pointKey) {
        return buildRequest(player, playerKey, permit, nonce, pointKey, System.currentTimeMillis());
    }

    static String buildRequest(String player, String playerKey, String permit,
                               String nonce, String pointKey, long now) {
        byte[] permitBytes = decodeToken(permit, 12);
        byte[] nonceBytes = decodeToken(nonce, 8);
        byte[] pointHash = sha256(pointKey == null ? "" : pointKey);
        ByteBuffer plain = ByteBuffer.allocate(38);
        plain.put(REQUEST_MAGIC);
        plain.put(permitBytes);
        plain.put(nonceBytes);
        putTimestamp(plain, now);
        plain.put(pointHash, 0, 8);
        return sealWire(REQUEST_PREFIX, player, playerKey, plain.array());
    }

    public static String buildDirectRequest(String player, String playerKey,
                                            String permit, String nonce, String pointKey,
                                            double targetX, double targetZ, String targetDimension,
                                            double originX, double originZ, String originDimension) {
        return buildDirectRequest(player, playerKey, permit, nonce, pointKey,
                targetX, targetZ, targetDimension, originX, originZ, originDimension,
                System.currentTimeMillis());
    }

    static String buildDirectRequest(String player, String playerKey,
                                     String permit, String nonce, String pointKey,
                                     double targetX, double targetZ, String targetDimension,
                                     double originX, double originZ, String originDimension,
                                     long now) {
        byte[] permitBytes = decodeToken(permit, 12);
        byte[] nonceBytes = decodeToken(nonce, 8);
        byte[] pointHash = sha256(pointKey == null ? "" : pointKey);
        ByteBuffer plain = ByteBuffer.allocate(DIRECT_REQUEST_PLAIN_BYTES);
        plain.put(DIRECT_REQUEST_MAGIC);
        plain.put(permitBytes);
        plain.put(nonceBytes);
        putTimestamp(plain, now);
        plain.put(pointHash, 0, 8);
        putCoordinate(plain, targetX);
        putCoordinate(plain, targetZ);
        putCoordinate(plain, originX);
        putCoordinate(plain, originZ);
        plain.put((byte) dimensionCode(targetDimension));
        plain.put((byte) dimensionCode(originDimension));
        return sealWire(DIRECT_REQUEST_PREFIX, player, playerKey, plain.array());
    }

    static DirectRequest openDirectRequest(String player, String playerKey, String wire, long now) {
        String packet = findWire(wire, DIRECT_REQUEST_PREFIX);
        if (player == null || playerKey == null || packet == null) return null;
        try {
            byte[] plain = openWire(player, playerKey, packet, DIRECT_REQUEST_PREFIX);
            ByteBuffer in = ByteBuffer.wrap(plain);
            if (plain.length != DIRECT_REQUEST_PLAIN_BYTES
                    || !magicEquals(in, DIRECT_REQUEST_MAGIC)) return null;
            byte[] permit = new byte[12];
            byte[] nonce = new byte[8];
            in.get(permit);
            in.get(nonce);
            long timestamp = readTimestamp(in);
            if (Math.abs(now - timestamp) > DIRECT_REQUEST_TTL_MS) return null;
            in.position(in.position() + 8);
            double targetX = readCoordinate(in);
            double targetZ = readCoordinate(in);
            double originX = readCoordinate(in);
            double originZ = readCoordinate(in);
            int targetDimension = Byte.toUnsignedInt(in.get());
            int originDimension = Byte.toUnsignedInt(in.get());
            return new DirectRequest(B64.encodeToString(permit), B64.encodeToString(nonce),
                    timestamp, targetX, targetZ, targetDimension,
                    originX, originZ, originDimension);
        } catch (Exception ignored) {
            return null;
        }
    }

    public static Ack openAck(String player, String playerKey, String wire) {
        String packet = findWire(wire, ACK_PREFIX);
        if (player == null || playerKey == null || packet == null
                || packet.length() > MAX_WIRE_CHARS) {
            return null;
        }
        try {
            byte[] plain = openWire(player, playerKey, packet, ACK_PREFIX);
            ByteBuffer in = ByteBuffer.wrap(plain);
            if (plain.length < 30 || !magicEquals(in, ACK_MAGIC)) return null;
            byte[] permit = new byte[12];
            byte[] nonce = new byte[8];
            in.get(permit);
            in.get(nonce);
            long ts = readTimestamp(in);
            int status = Byte.toUnsignedInt(in.get());
            int botLength = Byte.toUnsignedInt(in.get());
            if (botLength > 16 || in.remaining() != botLength
                    || Math.abs(System.currentTimeMillis() - ts) > 60_000L) {
                return null;
            }
            byte[] bot = new byte[botLength];
            in.get(bot);
            return new Ack(B64.encodeToString(permit), B64.encodeToString(nonce),
                    status == 1, new String(bot, StandardCharsets.UTF_8), status == 2);
        } catch (Exception ignored) {
            return null;
        }
    }

    public static boolean isAck(String text) {
        return findWire(text, ACK_PREFIX) != null;
    }

    public static boolean isRequest(String text) {
        return findWire(text, REQUEST_PREFIX) != null
                || findWire(text, DIRECT_REQUEST_PREFIX) != null;
    }

    /**
     * Game chat decorates private messages with player names, colors, and arrows.
     * Find the protocol token inside that wrapper without accepting a token embedded
     * in a longer identifier.
     */
    private static String findWire(String text, String prefix) {
        if (text == null || prefix == null) return null;
        int from = 0;
        while (from < text.length()) {
            int start = text.indexOf(prefix, from);
            if (start < 0) return null;
            boolean leftBoundary = start == 0 || !wireChar(text.charAt(start - 1));
            int end = start + prefix.length();
            while (end < text.length() && wireChar(text.charAt(end))) end++;
            if (leftBoundary && end > start + prefix.length()
                    && end - start <= MAX_WIRE_CHARS) {
                return text.substring(start, end);
            }
            from = start + prefix.length();
        }
        return null;
    }

    private static boolean wireChar(char value) {
        return value >= 'A' && value <= 'Z'
                || value >= 'a' && value <= 'z'
                || value >= '0' && value <= '9'
                || value == '_' || value == '-';
    }

    static String sealAck(String player, String playerKey, String permit, String nonce,
                          boolean ok, String botId, long now) {
        return sealAck(player, playerKey, permit, nonce, ok, false, botId, now);
    }

    static String sealAck(String player, String playerKey, String permit, String nonce,
                          boolean ok, boolean retryable, String botId, long now) {
        byte[] permitBytes = decodeToken(permit, 12);
        byte[] nonceBytes = decodeToken(nonce, 8);
        byte[] bot = (botId == null ? "" : botId).getBytes(StandardCharsets.UTF_8);
        if (bot.length > 16) bot = java.util.Arrays.copyOf(bot, 16);
        ByteBuffer plain = ByteBuffer.allocate(32 + bot.length);
        plain.put(ACK_MAGIC);
        plain.put(permitBytes);
        plain.put(nonceBytes);
        putTimestamp(plain, now);
        plain.put((byte) (ok ? 1 : retryable ? 2 : 0));
        plain.put((byte) bot.length);
        plain.put(bot);
        return sealWire(ACK_PREFIX, player, playerKey, plain.array());
    }

    private static String sealWire(String prefix, String player, String playerKey, byte[] plain) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(playerKey), new GCMParameterSpec(128, iv));
            cipher.updateAAD((AAD_DOMAIN + player).getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plain);
            ByteBuffer out = ByteBuffer.allocate(iv.length + encrypted.length);
            out.put(iv).put(encrypted);
            String wire = prefix + B64.encodeToString(out.array());
            if (wire.length() > MAX_WIRE_CHARS) throw new IllegalArgumentException("relay_wire_too_long");
            return wire;
        } catch (Exception error) {
            throw new IllegalArgumentException("relay_seal_failed", error);
        }
    }

    private static byte[] openWire(String player, String playerKey, String wire, String prefix)
            throws Exception {
        byte[] packed = B64D.decode(wire.substring(prefix.length()));
        if (packed.length < 12 + 16) throw new IllegalArgumentException("relay_wire_short");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(playerKey), new GCMParameterSpec(128, packed, 0, 12));
        cipher.updateAAD((AAD_DOMAIN + player).getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(packed, 12, packed.length - 12);
    }

    private static SecretKeySpec key(String playerKey) throws Exception {
        byte[] derived = sha256(KEY_DOMAIN + playerKey);
        return new SecretKeySpec(java.util.Arrays.copyOf(derived, 32), "AES");
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static byte[] decodeToken(String token, int expected) {
        byte[] bytes = B64D.decode(token);
        if (bytes.length != expected) throw new IllegalArgumentException("bad_relay_token");
        return bytes;
    }

    private static void putCoordinate(ByteBuffer out, double value) {
        int fixed = INVALID_COORDINATE;
        if (Double.isFinite(value) && Math.abs(value) <= 30_000_000D) {
            long scaled = Math.round(value * 10D);
            if (scaled > Integer.MIN_VALUE && scaled <= Integer.MAX_VALUE) {
                fixed = (int) scaled;
            }
        }
        out.putInt(fixed);
    }

    private static double readCoordinate(ByteBuffer in) {
        int fixed = in.getInt();
        return fixed == INVALID_COORDINATE ? Double.NaN : fixed / 10D;
    }

    private static int dimensionCode(String dimension) {
        String value = dimension == null ? "" : dimension.trim().toLowerCase(java.util.Locale.ROOT);
        if (value.contains("nether")) return 2;
        if (value.contains("the_end") || value.endsWith(":end") || "end".equals(value)) return 3;
        if (value.contains("overworld") || "world".equals(value)) return 1;
        return 0;
    }

    private static boolean magicEquals(ByteBuffer in, byte[] expected) {
        for (byte b : expected) {
            if (in.get() != b) return false;
        }
        return true;
    }

    private static void putTimestamp(ByteBuffer out, long timestamp) {
        if (timestamp < 0 || timestamp >= (1L << 48)) {
            throw new IllegalArgumentException("bad_timestamp");
        }
        out.put((byte) (timestamp >>> 40));
        out.put((byte) (timestamp >>> 32));
        out.put((byte) (timestamp >>> 24));
        out.put((byte) (timestamp >>> 16));
        out.put((byte) (timestamp >>> 8));
        out.put((byte) timestamp);
    }

    private static long readTimestamp(ByteBuffer in) {
        long timestamp = 0;
        for (int i = 0; i < 6; i++) timestamp = (timestamp << 8) | Byte.toUnsignedLong(in.get());
        return timestamp;
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }
}
