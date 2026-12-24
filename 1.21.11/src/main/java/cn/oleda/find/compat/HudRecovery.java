package cn.oleda.find.compat;

/** Coordinates temporary HUD masks and the return to normal gameplay. */
final class HudRecovery {
    private final java.util.Map<Object, Boolean> owners = new java.util.IdentityHashMap<>();
    private int recoveryTicks;
    private final java.util.Map<Object, Boolean> preserved = new java.util.IdentityHashMap<>();
    private boolean restoreHidden;

    void hold(Object owner, boolean hidden) {
        if (owners.isEmpty() && !preserved.containsKey(owner)) restoreHidden = false;
        owners.put(owner, hidden);
        recoveryTicks = 20;
    }

    void holdPreserving(Object owner, boolean currentHidden) {
        preserved.putIfAbsent(owner, owners.isEmpty() ? currentHidden : restoreHidden);
        hold(owner, true);
    }

    void release(Object owner) {
        Boolean previous = preserved.remove(owner);
        if (previous != null) restoreHidden = previous;
        if (owners.remove(owner) != null) recoveryTicks = 20;
    }

    boolean reconcile(boolean currentHidden) {
        if (owners.containsValue(Boolean.TRUE)) return true;
        return !owners.isEmpty() ? false : recoveryTicks > 0 ? restoreHidden : currentHidden;
    }

    boolean tick(boolean currentHidden) {
        boolean desired = reconcile(currentHidden);
        // An overlapping photo/cinematic mask may outlive the original selector.
        // Start the retry window only once every intentional hide owner has released.
        if (owners.isEmpty() && recoveryTicks > 0) recoveryTicks--;
        return desired;
    }
}
