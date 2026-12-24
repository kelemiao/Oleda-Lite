package cn.oleda.find.localflight;

final class WalkTargetMath {
    private WalkTargetMath() {
    }

    static int referenceY(Integer specifiedY, int reachableSurfaceY) {
        return specifiedY == null ? reachableSurfaceY : specifiedY;
    }
}
