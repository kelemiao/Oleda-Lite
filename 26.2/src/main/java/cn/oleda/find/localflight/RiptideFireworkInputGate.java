package cn.oleda.find.localflight;

/**
 * Deduplicates physical use presses and the vanilla {@code startUseItem}
 * fallback. Disabled mode always passes the original input through untouched.
 */
public final class RiptideFireworkInputGate {
    public record Decision(boolean consume, boolean trigger) {
    }

    public static final Decision PASS = new Decision(false, false);
    public static final Decision CONSUME = new Decision(true, false);
    public static final Decision TRIGGER = new Decision(true, true);

    private boolean capturedPress;

    public Decision press(boolean active) {
        if (!active) {
            return resetAndPass();
        }
        if (capturedPress) {
            return CONSUME;
        }
        capturedPress = true;
        return TRIGGER;
    }

    public Decision repeat(boolean active) {
        if (!active) {
            return resetAndPass();
        }
        return CONSUME;
    }

    public Decision release(boolean active) {
        boolean captured = capturedPress;
        capturedPress = false;
        // A physical release must not reach vanilla while this mode owns the
        // charge. Vanilla would release a partially charged trident immediately
        // and bypass the controller's timed impulse.
        return active && captured ? CONSUME : PASS;
    }

    public Decision fallback(boolean active, boolean clickQueued) {
        if (!active) {
            return resetAndPass();
        }
        if (!clickQueued || capturedPress) {
            capturedPress = true;
            return CONSUME;
        }
        capturedPress = true;
        return TRIGGER;
    }

    public void reset() {
        capturedPress = false;
    }

    private Decision resetAndPass() {
        capturedPress = false;
        return PASS;
    }
}
