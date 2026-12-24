package cn.oleda.find.localflight;

/** Select the existing phase before vanilla commits a screen transition. */
final class TakeoffMaskContinuity {
    private TakeoffMaskContinuity() {}

    static <T> T select(T requested, T live, boolean terrainLoading, boolean allowed) {
        return allowed && live != null && (requested == null || terrainLoading) ? live : requested;
    }
}
