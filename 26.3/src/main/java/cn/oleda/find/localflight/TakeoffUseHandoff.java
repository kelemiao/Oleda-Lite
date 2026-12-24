package cn.oleda.find.localflight;

/**
 * Coordinates the transition from a player-owned use (for example offhand
 * food) to the automatic flight's main-hand trident charge.
 *
 * <p>The server processes the release and the following use as two packets.
 * Starting the trident in the same tick as the release can therefore leave the
 * client's old use latch in place while the server has already moved on. This
 * small state machine makes that ordering explicit and keeps retrying until
 * the local latch is really clear.</p>
 */
final class TakeoffUseHandoff {
	static final long RELEASE_SETTLE_MS = 75L;

	enum ObservedUse {
		NONE,
		MAINHAND_TRIDENT,
		OTHER
	}

	enum Decision {
		START_MAINHAND_TRIDENT,
		ADOPT_MAINHAND_TRIDENT,
		RELEASE_AND_WAIT,
		WAIT_FOR_CLEAR
	}

	private long releasedAt = -1L;
	private int releases;

	Decision decide(ObservedUse observed, long now) {
		if (observed == ObservedUse.MAINHAND_TRIDENT) {
			reset();
			return Decision.ADOPT_MAINHAND_TRIDENT;
		}
		if (observed == ObservedUse.NONE) {
			if (releasedAt >= 0 && now - releasedAt < RELEASE_SETTLE_MS) {
				return Decision.WAIT_FOR_CLEAR;
			}
			reset();
			return Decision.START_MAINHAND_TRIDENT;
		}
		if (releasedAt < 0 || now - releasedAt >= RELEASE_SETTLE_MS) {
			releasedAt = now;
			releases++;
			return Decision.RELEASE_AND_WAIT;
		}
		return Decision.WAIT_FOR_CLEAR;
	}

	/**
	 * Record a RELEASE_USE_ITEM that FlightController sends even when the local
	 * using latch is already false. Vanilla can clear the local latch when a
	 * screen opens without sending a release, while the server still owns an
	 * offhand-food use and ignores the first trident charge.
	 */
	void noteExplicitRelease(long now) {
		releasedAt = now;
		releases++;
	}

	static boolean keepsVanillaUseBlocked(Decision decision) {
		return decision == Decision.RELEASE_AND_WAIT || decision == Decision.WAIT_FOR_CLEAR;
	}

	int releases() {
		return releases;
	}

	void reset() {
		releasedAt = -1L;
		releases = 0;
	}
}
