package cn.oleda.find.localflight;

/** Keeps local-flight ownership and bot ordering mutually exclusive. */
public final class FlightHandoffPolicy {
    private FlightHandoffPolicy() {
    }

    public static boolean shouldReleaseLocalForBot(boolean botOrderReady, boolean localFlightRunning) {
        return botOrderReady && localFlightRunning;
    }
}
