package cn.oleda.find.secure;

import cn.oleda.find.FastArrivalKeyManager;
import com.google.gson.JsonObject;
import java.util.Objects;

/** Latest raw view used only for server authorization; no history or local presence decision. */
public final class SessionObservations {
    private static final long MAX_SAFE_SEQUENCE = 9_007_199_254_740_991L;
    private record View(double yaw, double pitch, long seq) {}
    private record Binding(String sessionId, String kid, String key) {}
    private static volatile View latest;
    private static volatile Binding binding;
    private static long sequence;

    private SessionObservations() {}

    /** Called on the main tick with raw player values; HTTP threads only read the immutable snapshot. */
    static synchronized void capture(float yaw, float pitch) {
        sequence = Math.min(sequence + 1L, MAX_SAFE_SEQUENCE);
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            latest = null;
            return;
        }
        double normalizedYaw = ((double) yaw % 360.0 + 540.0) % 360.0 - 180.0;
        latest = new View(normalizedYaw, Math.max(-90.0, Math.min(90.0, pitch)), sequence);
    }

    static void bind(String sessionId, String kid, String key) {
        binding = new Binding(sessionId, kid, key);
    }

    static void unbind() { binding = null; }

    static synchronized void clear() {
        binding = null;
        latest = null;
        sequence = 0L;
    }

    /** Attach observations only to authenticated API requests, never enroll, responses, or asset hosts. */
    public static JsonObject forRequest(JsonObject payload, String key, String aad) {
        String prefix = "POST /v1/fast-arrivals";
        if (aad == null || !(aad.equals(prefix) || aad.startsWith(prefix + "/"))) return payload;
        String path = aad.substring(prefix.length());
        if (path.equals("/enroll") || path.startsWith("/enroll/")
                || path.equals("/confirm") || path.startsWith("/confirm/")) return payload;
        JsonObject result = payload.deepCopy();
        result.remove("view");
        result.remove("sessionId");
        View snapshot = latest;
        if (snapshot != null && Objects.equals(key, FastArrivalKeyManager.currentKey())) {
            JsonObject view = new JsonObject();
            view.addProperty("yaw", snapshot.yaw());
            view.addProperty("pitch", snapshot.pitch());
            view.addProperty("seq", snapshot.seq());
            result.add("view", view);
        }
        Binding current = binding;
        if (current != null && !path.equals("/session/attest")
                && Objects.equals(current.key(), key)
                && Objects.equals(current.key(), FastArrivalKeyManager.currentKey())
                && Objects.equals(current.kid(), FastArrivalKeyManager.currentKid())) {
            result.addProperty("sessionId", current.sessionId());
        }
        return result;
    }
}
