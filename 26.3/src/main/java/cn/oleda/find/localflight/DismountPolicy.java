package cn.oleda.find.localflight;

final class DismountPolicy {
	enum Decision { WAITING, CONTINUE, TIMEOUT }

	private static final long TIMEOUT_MS = 5_000L;
	private static final long SHIFT_RETRY_MS = 500L;

	private DismountPolicy() {}

	static Decision decision(boolean passenger, long now, long enteredAt) {
		if (!passenger) return Decision.CONTINUE;
		return now - enteredAt > TIMEOUT_MS ? Decision.TIMEOUT : Decision.WAITING;
	}

	static boolean shouldRequestShift(long now, long lastRequestAt) {
		return now - lastRequestAt >= SHIFT_RETRY_MS;
	}
}
