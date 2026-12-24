package cn.oleda.find.localflight;

final class AscentRecovery {
    private AscentRecovery() {}

    static boolean shouldLand(double startY, double peakY, double currentY, double verticalVelocity) {
        return peakY - startY >= 24 && peakY - currentY >= 16 && verticalVelocity <= -1.0;
    }
}
