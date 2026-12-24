package cn.oleda.find.localflight;

import java.util.Locale;

/** Pure sound-routing rule shared by the mixin and regression tests. */
public final class FlightSoundGate {
    private static final String TRIDENT_PREFIX = "item.trident.";

    private FlightSoundGate() {
    }

    public static boolean shouldSuppress(boolean enabled, boolean flightActive, String soundId) {
        return enabled && flightActive && isTridentSound(soundId);
    }

    public static boolean isTridentSound(String soundId) {
        if (soundId == null || soundId.isBlank()) return false;
        String path = soundId.toLowerCase(Locale.ROOT);
        int namespace = path.indexOf(':');
        if (namespace >= 0) path = path.substring(namespace + 1);
        return path.startsWith(TRIDENT_PREFIX);
    }
}
