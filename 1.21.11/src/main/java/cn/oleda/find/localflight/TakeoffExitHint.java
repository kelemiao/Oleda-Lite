package cn.oleda.find.localflight;

/** Wall-clock fade state for the first black-loading hint of a flight. */
final class TakeoffExitHint {
    static final long DISPLAY_MS = 700L;
    static final long FADE_MS = 300L;
    private long shownAt = -1L;

    void reset() {
        shownAt = -1L;
    }

    void arm(long now) {
        if (shownAt < 0L) shownAt = now;
    }

    float alpha(long now) {
        if (shownAt < 0L) return 0f;
        long elapsed = Math.max(0L, now - shownAt);
        if (elapsed <= DISPLAY_MS) return 1f;
        long fadeElapsed = elapsed - DISPLAY_MS;
        if (fadeElapsed >= FADE_MS) return 0f;
        return 1f - fadeElapsed / (float) FADE_MS;
    }
}
