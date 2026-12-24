package cn.oleda.find.onboarding;

import cn.oleda.find.FastArrivalKeyManager;
import cn.oleda.find.OledaFind;
import cn.oleda.find.secure.SecureSession;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;

/**
 * Lite edition: one connection-wide gate for the entry points.
 *
 * <p>No device key, server session, font or first-run setup is required to fly. {@link #ready()}
 * only asks for a player in a world. Whatever the server unlocks (structure index, {@code /xfind}
 * data, town transit, bot relay) keeps its own session checks where it is used.
 */
public final class ClientAccess {
    private static volatile long generation;

    private ClientAccess() {
    }

    /** Kept for the entry point; Lite has no first-install choice to make. */
    public static void initialize(boolean needsChoice) {
        reset();
    }

    /** Ordinary actions are available as soon as there is a world to act in. */
    public static boolean ready() {
        return setupReady();
    }

    public static boolean setupReady() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.player != null && mc.level != null;
    }

    /** A new connection invalidates everything that was prepared for the previous one. */
    public static void reset() {
        generation++;
    }

    public static long generation() {
        return generation;
    }

    public static void register() {
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(ClientAccess::reset));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
    }

    public static void tick(Minecraft mc) {
    }

    /** Lite never shows a first-install setup, so nothing may treat a launch as one. */
    public static boolean firstInstall() {
        return false;
    }

    /** Lite never hides chat: there is no welcome to protect and no registration to wait for. */
    public static boolean allowDisplayedChat() {
        return true;
    }

    /** {@code /xfind 重试}: re-arms the server connection and the index load. */
    public static int retryInitialization() {
        FastArrivalKeyManager.retryInitialization();
        SecureSession.retryInitialization();
        OledaFind.retryInitializationData();
        return 1;
    }

}
