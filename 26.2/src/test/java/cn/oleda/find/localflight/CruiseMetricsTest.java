package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CruiseMetricsTest {
    @Test
    void includesZeroSpeedAndRecoveryInTimeWeightedCruiseSpeed() {
        CruiseMetrics metrics = new CruiseMetrics();
        metrics.sample(0, 0, false);
        metrics.sample(100, 200, false);
        metrics.sample(200, 0, true);
        metrics.sample(700, 0, true);
        metrics.sample(1_000, 200, false);
        assertEquals("ms=1000 avg_mps=50.00 progress_mps=44.00 recoveries=1 recovery_ms=800",
                metrics.summary(44));
    }
}
