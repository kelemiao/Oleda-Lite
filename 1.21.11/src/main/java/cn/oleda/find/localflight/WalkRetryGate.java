package cn.oleda.find.localflight;

/**
 * Dispatches a walk as soon as Baritone's world and the player's chunks are
 * ready, then limits retries after Baritone has gone idle without reaching the
 * goal. There is deliberately no wall-clock backoff: readiness is the trigger,
 * and the circuit breaker is what prevents a hot retry loop.
 */
final class WalkRetryGate {
    enum Decision { ACTIVE, INITIAL, RETRY, WAIT, EXHAUSTED }

    private final int maxRetries;
    private int retries;
    private boolean initialDispatched;

    WalkRetryGate(int maxRetries) {
        this.maxRetries = Math.max(0, maxRetries);
    }

    void start() {
        retries = 0;
        initialDispatched = false;
    }

    /**
     * Advances the per-tick walk gate.
     *
     * @param pathActive Baritone currently owns an active path/calculation
     * @param environmentReady Baritone has a current world and the player's
     *                         3x3 chunk neighbourhood is loaded
     */
    Decision next(boolean pathActive, boolean environmentReady) {
        if (pathActive) {
            return Decision.ACTIVE;
        }
        if (!environmentReady) {
            return Decision.WAIT;
        }
        if (!initialDispatched) {
            initialDispatched = true;
            return Decision.INITIAL;
        }
        if (retries >= maxRetries) {
            return Decision.EXHAUSTED;
        }
        retries++;
        return Decision.RETRY;
    }

    int retries() {
        return retries;
    }

    void reset() {
        retries = 0;
        initialDispatched = false;
    }
}
