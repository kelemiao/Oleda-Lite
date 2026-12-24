package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RiptideFireworkHudTextTest {
    @Test
    void metricsAlwaysExposeLiveAndPeakSpeed() {
        assertEquals("速度 132m/s · 峰值 201m/s",
                RiptideFireworkHudText.metrics(132.4, 201.2));
    }

    @Test
    void manualReadyAndAutoTimingHaveDistinctStatusLabels() {
        assertEquals("手动 · 已就绪 · 间隔 850ms",
                RiptideFireworkHudText.status(false, true, true, 850L));
        assertEquals("自动时序 · 蓄力中 · 间隔 1040ms",
                RiptideFireworkHudText.status(true, false, true, 1_040L));
    }

    @Test
    void firstClickDoesNotShowAnInvalidInterval() {
        assertEquals("手动 · 蓄力中",
                RiptideFireworkHudText.status(false, false, true, -1L));
    }
}
