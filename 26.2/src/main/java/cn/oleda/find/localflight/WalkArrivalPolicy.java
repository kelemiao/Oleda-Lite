package cn.oleda.find.localflight;

/** Only relax an explicit height after bounded attempts, with XZ already at the destination. */
public final class WalkArrivalPolicy {
    private WalkArrivalPolicy() {
    }

    public static boolean isVerticalTargetFallback(boolean hasY, boolean exhausted, boolean timedOut, double horizontal) {
        return hasY && (exhausted || timedOut) && Double.isFinite(horizontal)
                && horizontal >= 0.0 && horizontal <= 6.0;
    }

    public static boolean shouldFinishNormally(boolean alreadyArrived, boolean hasY, boolean exhausted,
                                               boolean timedOut, double horizontal) {
        return alreadyArrived || isVerticalTargetFallback(hasY, exhausted, timedOut, horizontal);
    }
}
