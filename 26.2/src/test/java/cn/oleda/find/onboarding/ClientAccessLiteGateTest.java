package cn.oleda.find.onboarding;

import cn.oleda.find.FastArrivalKeyManager;
import cn.oleda.find.OledaFind;
import cn.oleda.find.secure.SecureSession;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Lite edition gate, run against the real {@link ClientAccess} without a game or window.
 *
 * <p>Everything the full edition demanded before an entry point opened is deliberately left
 * unset here: no device key, no server session, no fonts, no config and no visual choice.
 * A player in a world is the only requirement. How a notice reaches that player is
 * OverlayNoticeTest's business.
 */
class ClientAccessLiteGateTest {
    private static Unsafe unsafe;
    private final Map<Field, Object> saved = new LinkedHashMap<>();
    private Minecraft client;
    private LocalPlayer player;
    private ClientLevel level;

    @BeforeAll static void bootstrap() throws Exception {
        // A player is an Entity; its static initialiser registers vanilla content and needs the bootstrap.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        Field singleton = Unsafe.class.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        unsafe = (Unsafe) singleton.get(null);
    }

    @BeforeEach void connect() throws Exception {
        set(FastArrivalKeyManager.class, "key", null);
        set(FastArrivalKeyManager.class, "kid", null);
        set(SecureSession.class, "dataKey", null);
        set(SecureSession.class, "leaseUntil", 0L);
        set(OledaFind.class, "config", null);
        set(Minecraft.class, "instance", null);
        player = allocate(LocalPlayer.class);
        level = allocate(ClientLevel.class);
        client = allocate(Minecraft.class);
    }

    @AfterEach void restore() throws Exception {
        set(Minecraft.class, "instance", null);
        ClientAccess.reset();
        for (var entry : saved.entrySet()) entry.getKey().set(null, entry.getValue());
    }

    @Test void aPlayerInAWorldIsTheOnlyRequirement() throws Exception {
        assertFalse(ClientAccess.ready(), "no game: nothing is ready");
        set(Minecraft.class, "instance", client);
        assertFalse(ClientAccess.ready(), "a game without a world is not enough");
        client.player = player;
        assertFalse(ClientAccess.ready(), "a player without a level is not enough");
        client.level = level;
        assertTrue(ClientAccess.ready(), "key, session, fonts and first-run setup must not be asked for");
        assertTrue(ClientAccess.setupReady(), "the setup gate no longer waits for a visible first-run window");
        assertFalse(SecureSession.hasSession(), "fixture: no server session exists at this point");
        client.level = null;
        assertFalse(ClientAccess.ready(), "leaving the world closes the gate again");
    }

    @Test void initializeNeverChangesTheAnswerAndLiteHasNoFirstInstall() throws Exception {
        assertFalse(ClientAccess.firstInstall(), "no launch may count as a first install");
        assertTrue(ClientAccess.allowDisplayedChat(), "Lite never hides server chat behind a welcome");
        ClientAccess.initialize(true);
        assertFalse(ClientAccess.ready());
        set(Minecraft.class, "instance", client);
        client.player = player;
        client.level = level;
        ClientAccess.initialize(false);
        assertTrue(ClientAccess.ready(), "the flag the entry point passes is irrelevant in Lite");
        ClientAccess.tick(client);
        assertTrue(ClientAccess.ready(), "ticking has nothing left to wait for");
    }

    @Test void everyConnectionEndAdvancesTheGeneration() throws Exception {
        long before = ClientAccess.generation();
        ClientAccess.reset(); // DISCONNECT
        ClientAccess.reset(); // JOIN
        assertTrue(ClientAccess.generation() > before);
        ClientAccess.initialize(true);
        assertTrue(ClientAccess.generation() > before + 2, "initialize also starts a new connection");

        String source = Files.readString(Path.of("src/main/java/cn/oleda/find/onboarding/ClientAccess.java"));
        assertTrue(source.contains("ClientPlayConnectionEvents.JOIN.register("), "JOIN must reset the gate");
        assertTrue(source.contains("ClientPlayConnectionEvents.DISCONNECT.register("), "DISCONNECT must reset the gate");
        assertFalse(source.contains("SecureSession.hasSession()"), "the gate must not consult the server session");
    }

    private void set(Class<?> type, String name, Object value) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        if (!saved.containsKey(f)) saved.put(f, f.get(null));
        f.set(null, value);
    }

    private static <T> T allocate(Class<T> type) throws InstantiationException {
        return type.cast(unsafe.allocateInstance(type));
    }
}
