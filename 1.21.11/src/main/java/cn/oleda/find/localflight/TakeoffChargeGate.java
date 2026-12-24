package cn.oleda.find.localflight;

/**
 * Real charge and release ordering for the vertical riptide takeoff cycle.
 */
final class TakeoffChargeGate {
	static final double ENTRY_TOLERANCE = 5.0;
	static final int ENTRY_LEAD_TICKS = 8;
	private static final double IMPULSE_PER_TICK = 3.0;
	/**
	 * Stop starting new takeoff kicks this close to cruise altitude. r19's final
	 * kick at y~618 carried the aircraft to y~940, so the residual ascent from the
	 * prior kick needs about 200 blocks of room; 45 blocks was far too late.
	 */
	static final double ASCENT_STOP_MARGIN_BLOCKS = 200.0;
	/** Wait this long after a real release for the server's positive vertical motion packet. */
	static final long RESPONSE_WAIT_MS = 450;
	static final int MAX_UNANSWERED_RETRIES = 2;

	private boolean charging;
	private boolean entryCharge;
	private long startedAt;
	private long holdMs;
	private long releasedAt;
	private int releaseTick = -1;

	void begin(long now, long holdMs) {
		charging = true;
		entryCharge = false;
		startedAt = now;
		this.holdMs = Math.max(0, holdMs);
	}

	boolean canRelease(long now, int ticksUsingItem) {
		return charging && !entryCharge && TridentReleasePolicy.mayRelease(now - startedAt, holdMs, ticksUsingItem);
	}

	/** Reserve this use for cruise. Keep it latched through the first cruise steering tick. */
	void reserveForEntry() {
		entryCharge = charging;
	}

	boolean reservedForEntry() {
		return entryCharge;
	}

	/** If an unexpected interruption costs us the climb, reuse the charge at the apex. */
	void observeClimb(double vy) {
		if (vy <= 0) entryCharge = false;
	}

	static boolean canReachEntrySoon(double remaining, double vy) {
		if (remaining <= ENTRY_TOLERANCE || !Double.isFinite(vy)) return false;
		for (int tick = 0; tick < ENTRY_LEAD_TICKS; tick++) {
			vy = (vy - 0.08) * 0.98;
			if (vy <= 0) return false;
			remaining -= vy;
			if (remaining <= ENTRY_TOLERANCE) return true;
		}
		return false;
	}

	void released(long now, int tick) {
		charging = false;
		releasedAt = now;
		releaseTick = tick;
	}

	boolean canBeginNext(long now, int tick) {
		return !charging && TridentReleasePolicy.mayRestart(releaseTick, tick, now - releasedAt);
	}

	static boolean shouldUseJumpFallback(boolean riptideMode, boolean onGround, long launchIgniteAt,
			boolean kicking) {
		return !riptideMode && onGround && launchIgniteAt < 0 && !kicking;
	}

	static long takeoffHoldMs(long configuredHoldMs) {
		return configuredHoldMs;
	}

	static boolean responseTimedOut(long releasedAt, long now, double motionVy) {
		return releasedAt > 0 && motionVy <= 0.01 && now - releasedAt >= RESPONSE_WAIT_MS;
	}

	/** Near the cutoff, a release can still be in flight when the next charge becomes eligible. */
	static boolean awaitingMotion(long releasedAt, long now, double motionVy, double remaining,
			double margin) {
		return releasedAt > 0 && motionVy <= 0.01 && now - releasedAt < RESPONSE_WAIT_MS
				&& remaining <= Math.max(ASCENT_STOP_MARGIN_BLOCKS, margin);
	}

	/**
	 * Predict the apex for vertical elytra flight. At -90 degrees there is no horizontal
	 * lift. A kick adds about three blocks/tick only after a full charge. This projection
	 * is used solely for scheduling and never applied to the player.
	 */
	static double projectedRise(double vy, int chargeTicks) {
		double rise = 0;
		for (int tick = 0; tick < 200; tick++) {
			if (tick == chargeTicks) vy += IMPULSE_PER_TICK;
			vy = (vy - 0.08) * 0.98;
			if (vy <= 0 && tick >= chargeTicks) break;
			rise += vy;
		}
		return rise;
	}

	static boolean shouldStartNextAscentKick(double remaining, double margin, double vy,
			long holdMs, double band) {
		if (remaining <= ENTRY_TOLERANCE) return false;
		if (vy <= 0) return true;
		if (remaining > Math.max(ASCENT_STOP_MARGIN_BLOCKS, margin)) return true;
		// Keep coasting if we can reach the entry height. Allow a small forecast error.
		if (projectedRise(vy, -1) + ENTRY_TOLERANCE + 2 >= remaining) return false;
		int chargeTicks = (int) Math.ceil(holdMs / 50.0);
		return projectedRise(vy, chargeTicks) <= remaining + Math.min(30.0, band);
	}

	boolean isCharging() {
		return charging;
	}

	void reset() {
		charging = false;
		entryCharge = false;
		startedAt = 0;
		holdMs = 0;
		releaseTick = -1;
		releasedAt = 0;
	}
}
