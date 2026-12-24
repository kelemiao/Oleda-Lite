package cn.oleda.find.localflight;

/** Select who flies. Dimension changes are handled by local pre-transit/relay. */
public final class FlightModeSelector {
    public enum Mode { LOCAL, BOT }

    private FlightModeSelector() {
    }

    public static Mode choose(boolean automatic, boolean manualLocal, boolean gearReady) {
        return (automatic ? gearReady : manualLocal) ? Mode.LOCAL : Mode.BOT;
    }
}
