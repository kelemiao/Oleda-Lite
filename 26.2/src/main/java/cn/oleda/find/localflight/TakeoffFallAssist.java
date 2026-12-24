package cn.oleda.find.localflight;

final class TakeoffFallAssist {
	static final boolean ENABLED = false;
	static final double CONFIRMED_CLIMB_BLOCKS = 4.0;
	static final double TRIGGER_FALL_BLOCKS = 2.5;
	static final double MAX_BRIEF_FALL_BLOCKS = 12.0;
	static final double TRIGGER_DOWNWARD_VELOCITY = -0.1;
	static final double ASSIST_UP_VELOCITY = 0.42;
	static final int BOOTSTRAP_RELEASE_COUNT = 3;
	static final double BOOTSTRAP_MAX_RISE_BLOCKS = 1.5;

	private TakeoffFallAssist() {
	}

	static boolean shouldApply(boolean riptideMode, boolean ascending, boolean onGround,
			double startY, double peakY, double currentY, double verticalVelocity) {
		if (!ENABLED) return false;
		if (!riptideMode || !ascending || onGround) return false;
		double climb = peakY - startY;
		double fall = peakY - currentY;
		return climb >= CONFIRMED_CLIMB_BLOCKS
				&& fall >= TRIGGER_FALL_BLOCKS
				&& fall <= MAX_BRIEF_FALL_BLOCKS
				&& verticalVelocity <= TRIGGER_DOWNWARD_VELOCITY;
	}

	static boolean shouldBootstrap(boolean riptideMode, boolean ascending, int releasedTakeoffKicks,
			double startY, double peakY) {
		if (!ENABLED) return false;
		return riptideMode && ascending
				&& releasedTakeoffKicks >= BOOTSTRAP_RELEASE_COUNT
				&& peakY - startY < BOOTSTRAP_MAX_RISE_BLOCKS;
	}

	static double assistedVerticalVelocity(double currentVelocity) {
		return Math.max(currentVelocity, ASSIST_UP_VELOCITY);
	}

	static double bootstrapVerticalVelocity() {
		return ASSIST_UP_VELOCITY;
	}
}
