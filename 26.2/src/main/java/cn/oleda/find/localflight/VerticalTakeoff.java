package cn.oleda.find.localflight;
/** Horizontal centering only; vertical trident impulse remains server controlled. */
final class VerticalTakeoff {
    private VerticalTakeoff() {}
    static double correction(double error) { return Math.max(-.08, Math.min(.08, error * .35)); }
}
