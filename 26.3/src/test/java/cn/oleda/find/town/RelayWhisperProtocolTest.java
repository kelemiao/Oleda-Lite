package cn.oleda.find.town;

import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelayWhisperProtocolTest {
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    @Test
    void requestCarriesNoReadableIdentityAndStaysUnderTheServerLimit() {
        String player = "ExamplePlayer";
        String key = "player-key-" + UUID.randomUUID();
        String permit = B64.encodeToString(bytes(12));
        String nonce = B64.encodeToString(bytes(8));
        String packet = RelayWhisperProtocol.buildRequest(
                player, key, permit, nonce, "nk12:phome:22");

        assertTrue(packet.startsWith(RelayWhisperProtocol.REQUEST_PREFIX));
        assertTrue(packet.length() <= RelayWhisperProtocol.MAX_WIRE_CHARS);
        assertFalse(packet.contains(player));
        assertFalse(packet.contains("phome"));
        assertTrue(RelayWhisperProtocol.isRequest(packet));
    }

    @Test
    void directRequestCarriesEncryptedGeometryWithoutAnHttpPermit() {
        String player = "ExamplePlayer";
        String key = "player-key-" + UUID.randomUUID();
        String permit = B64.encodeToString(bytes(12));
        String nonce = B64.encodeToString(bytes(8));
        long now = System.currentTimeMillis();
        String packet = RelayWhisperProtocol.buildDirectRequest(
                player, key, permit, nonce, "nk12:phome:22",
                120.4, -80.2, "the_nether",
                880.1, 640.9, "minecraft:the_nether", now);

        RelayWhisperProtocol.DirectRequest decoded =
                RelayWhisperProtocol.openDirectRequest(player, key, packet, now);
        assertNotNull(decoded);
        assertEquals(permit, decoded.permit());
        assertEquals(nonce, decoded.nonce());
        assertEquals(120.4, decoded.targetX(), 0.01);
        assertEquals(-80.2, decoded.targetZ(), 0.01);
        assertEquals(880.1, decoded.originX(), 0.01);
        assertEquals(640.9, decoded.originZ(), 0.01);
        assertEquals(2, decoded.targetDimension());
        assertEquals(2, decoded.originDimension());
        assertTrue(packet.startsWith(RelayWhisperProtocol.DIRECT_REQUEST_PREFIX));
        assertTrue(packet.length() <= RelayWhisperProtocol.MAX_WIRE_CHARS);
        assertNull(RelayWhisperProtocol.openDirectRequest(
                player, key, packet, now + 20_001L));
    }

    @Test
    void encryptedAcknowledgementRoundTripsAndRejectsTampering() {
        String player = "ExamplePlayer";
        String key = "player-key-" + UUID.randomUUID();
        String permit = B64.encodeToString(bytes(12));
        String nonce = B64.encodeToString(bytes(8));
        String ack = RelayWhisperProtocol.sealAck(
                player, key, permit, nonce, true, "bot12", System.currentTimeMillis());

        RelayWhisperProtocol.Ack decoded = RelayWhisperProtocol.openAck(player, key, ack);
        assertNotNull(decoded);
        assertEquals(permit, decoded.permit());
        assertEquals(nonce, decoded.nonce());
        assertTrue(decoded.ok());
        assertEquals("bot12", decoded.botId());
        assertTrue(ack.length() <= RelayWhisperProtocol.MAX_WIRE_CHARS);

        int at = ack.length() - 3;
        char replacement = ack.charAt(at) == 'A' ? 'B' : 'A';
        String tampered = ack.substring(0, at) + replacement + ack.substring(at + 1);
        assertNull(RelayWhisperProtocol.openAck(player, key, tampered));
    }

    @Test
    void decoratedRelayWhisperStillReachesTheProtocol() {
        String player = "ExamplePlayer";
        String key = "player-key-" + UUID.randomUUID();
        String permit = B64.encodeToString(bytes(12));
        String nonce = B64.encodeToString(bytes(8));
        String ack = RelayWhisperProtocol.sealAck(
                player, key, permit, nonce, true, "bot1", System.currentTimeMillis());
        String request = RelayWhisperProtocol.buildRequest(
                player, key, permit, nonce, "nk34:phome:22");
        String chatPrefix = "§6[!]§r [OlelaNK ➦ " + player + "] ";

        assertTrue(RelayWhisperProtocol.isAck(chatPrefix + ack));
        assertTrue(RelayWhisperProtocol.isRequest(chatPrefix + request));
        RelayWhisperProtocol.Ack decoded = RelayWhisperProtocol.openAck(
                player, key, chatPrefix + ack);
        assertNotNull(decoded);
        assertEquals(permit, decoded.permit());
        assertTrue(decoded.ok());
    }

    @Test
    void transientBusyAcknowledgementRequestsAnotherAttempt() {
        String player = "ExamplePlayer";
        String key = "player-key-" + UUID.randomUUID();
        String permit = B64.encodeToString(bytes(12));
        String nonce = B64.encodeToString(bytes(8));
        String ack = RelayWhisperProtocol.sealAck(
                player, key, permit, nonce, false, true, "", System.currentTimeMillis());

        RelayWhisperProtocol.Ack decoded = RelayWhisperProtocol.openAck(player, key, ack);

        assertNotNull(decoded);
        assertFalse(decoded.ok());
        assertTrue(decoded.retryable());
    }

    private static byte[] bytes(int count) {
        byte[] out = new byte[count];
        for (int i = 0; i < count; i++) out[i] = (byte) (i + 1);
        return out;
    }
}
