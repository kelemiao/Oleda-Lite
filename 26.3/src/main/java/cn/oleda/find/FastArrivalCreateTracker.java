package cn.oleda.find;

import com.google.gson.JsonObject;

/** One submission owns its callbacks until a POST or self response confirms it. */
final class FastArrivalCreateTracker {
    private int attempt;
    private boolean open;
    private boolean retried;
    private long retryAt = -1;
    private String previousRequestId;
    private String confirmedRequestId;
    private JsonObject target;

    synchronized int begin() {
        return begin(null, null);
    }

    synchronized int begin(String previousRequestId, JsonObject target) {
        open = true;
        retried = false;
        retryAt = -1;
        this.previousRequestId = previousRequestId;
        this.confirmedRequestId = null;
        this.target = target == null ? null : target.deepCopy();
        return ++attempt;
    }

    /** A new self query can still see the old server record before POST arrives. */
    synchronized boolean acceptsSelf(JsonObject view) {
        if (!view.has("requestId") || view.get("requestId").isJsonNull()) return false;
        String id = view.get("requestId").getAsString();
        if (id.isBlank()) return false;
        if (target == null) return true; // Passive discovery, including reconnect recovery.
        if (confirmedRequestId != null) return confirmedRequestId.equals(id);
        if (id.equals(previousRequestId)) return false;
        return sameCoordinate(target, view, "x") && sameCoordinate(target, view, "y")
                && sameCoordinate(target, view, "z")
                && dimension(target).equals(dimension(view));
    }

    private static boolean sameCoordinate(JsonObject a, JsonObject b, String name) {
        boolean aHas = a.has(name) && !a.get(name).isJsonNull();
        boolean bHas = b.has(name) && !b.get(name).isJsonNull();
        if (!aHas || !bHas) return aHas == bHas;
        double av = a.get(name).getAsDouble(), bv = b.get(name).getAsDouble();
        return Double.isFinite(av) && Double.isFinite(bv) && Math.abs(av - bv) < 0.000001;
    }

    private static String dimension(JsonObject value) {
        if (!value.has("dimension") || value.get("dimension").isJsonNull()) return "";
        String dim = value.get("dimension").getAsString();
        return dim.startsWith("minecraft:") ? dim.substring(10) : dim;
    }

    synchronized boolean isCurrent(int candidate) {
        return open && candidate == attempt;
    }

    synchronized boolean scheduleRetry(int candidate, long now) {
        if (!isCurrent(candidate) || retried) return false;
        retryAt = now + 5_000L;
        return true;
    }

    synchronized int retry(long now) {
        if (!open || retried || retryAt < 0 || now < retryAt) return -1;
        retried = true;
        retryAt = -1;
        return ++attempt;
    }

    synchronized void confirmed() {
        open = false;
        retryAt = -1;
        ++attempt;
    }

    synchronized void confirmed(String requestId) {
        confirmed();
        confirmedRequestId = requestId;
    }

    synchronized void clear() {
        confirmed();
        target = null;
        previousRequestId = null;
        confirmedRequestId = null;
    }
}
