package cn.oleda.find.localflight;

/**
 * User intent and the temporary automatic-flight lease are separate states.
 *
 * <p>{@link #enabled()} is the X-key preference. {@link #active(boolean)}
 * additionally requires a live server authorization and that automatic flight
 * has not borrowed the use controls.
 */
final class RiptideFireworkMode {
    private boolean enabled;
    private boolean suspended;

    record DisableResult(boolean changed, boolean preserveFlightInput) {
    }

    boolean enabled() {
        return enabled;
    }

    boolean suspended() {
        return suspended;
    }

    boolean active(boolean clientAuthorized) {
        return clientAuthorized && enabled && !suspended;
    }

    boolean setEnabled(boolean value) {
        if (!value) {
            return disable().changed();
        }
        if (enabled) {
            return false;
        }
        enabled = true;
        return true;
    }

    DisableResult disable() {
        if (!enabled) {
            return new DisableResult(false, false);
        }
        boolean preserveFlightInput = suspended;
        enabled = false;
        suspended = false;
        return new DisableResult(true, preserveFlightInput);
    }

    boolean suspendForFlight() {
        if (!enabled || suspended) {
            return false;
        }
        suspended = true;
        return true;
    }

    boolean resumeAfterFlight() {
        if (!enabled || !suspended) {
            return false;
        }
        suspended = false;
        return true;
    }
}
