package cn.oleda.find.localflight;

/** Counts complete press-and-release space+E chords without counting key repeat events. */
final class TakeoffAbortChord {
    private final int triggerCount;
    private boolean spaceDown;
    private boolean eDown;
    private boolean chordLatched;
    private boolean awaitingRelease;
    private int count;

    TakeoffAbortChord(int triggerCount) {
        if (triggerCount < 1) throw new IllegalArgumentException("triggerCount must be positive");
        this.triggerCount = triggerCount;
    }

    /** Physical key actions: 0 = release, 1 = press; repeat (2) never counts. */
    boolean keyEvent(boolean taskActive, boolean isSpace, int action) {
        if (!taskActive) {
            reset();
            return false;
        }
        if (action == 1) return isSpace ? pressSpace() : pressE();
        if (action == 0) {
            if (isSpace) releaseSpace();
            else releaseE();
        }
        return false;
    }

    /**
     * Physical-key entry point used by the client. The names space/E are kept
     * below for the primitive state machine, but this overload follows the
     * current vanilla jump and inventory bindings.
     */
    boolean keyEvent(boolean taskActive, int key, int jumpKey, int inventoryKey, int action) {
        if (!taskActive) {
            reset();
            return false;
        }
        if (key == jumpKey) {
            return keyEvent(true, true, action);
        }
        if (key == inventoryKey) {
            return keyEvent(true, false, action);
        }
        return false;
    }

    boolean pressSpace() {
        spaceDown = true;
        return latchIfComplete();
    }

    boolean pressE() {
        eDown = true;
        return latchIfComplete();
    }

    void releaseSpace() {
        spaceDown = false;
        clearLatchWhenReleased();
    }

    void releaseE() {
        eDown = false;
        clearLatchWhenReleased();
    }

    void reset() {
        spaceDown = false;
        eDown = false;
        chordLatched = false;
        awaitingRelease = false;
        count = 0;
    }

    int count() {
        return count;
    }

    boolean triggered() {
        return count >= triggerCount;
    }

    private boolean latchIfComplete() {
        if (!spaceDown || !eDown || chordLatched || awaitingRelease) return false;
        chordLatched = true;
        awaitingRelease = true;
        if (count >= triggerCount) return false;
        count = Math.min(triggerCount, count + 1);
        return count == triggerCount;
    }

    private void clearLatchWhenReleased() {
        if (!spaceDown && !eDown) {
            chordLatched = false;
            awaitingRelease = false;
        }
    }
}
