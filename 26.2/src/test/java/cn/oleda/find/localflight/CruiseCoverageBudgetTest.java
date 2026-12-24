package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CruiseCoverageBudgetTest {
    @Test void threePercentIsRespectedAtEveryPrefixEvenUnderContinuousDemand() {
        CruiseCoverageBudget budget = new CruiseCoverageBudget(3);
        long used = 0;
        for (int tick = 1; tick <= 100_000; tick++) {
            budget.nextTick();
            if (budget.tryAcquire()) used++;
            assertTrue(100 * used <= 3L * tick, "Limit exceeded at " + tick);
        }
        assertEquals(3_000, used);
        assertEquals(used, budget.usedTicks());
    }

    @Test void zeroDisablesExtraAccelerationAndFullAllowanceDoesNotThrottle() {
        CruiseCoverageBudget none = new CruiseCoverageBudget(0);
        CruiseCoverageBudget full = new CruiseCoverageBudget(100);
        for (int tick = 0; tick < 100; tick++) {
            none.nextTick(); full.nextTick();
            assertFalse(none.tryAcquire());
            assertTrue(full.tryAcquire());
        }
        assertEquals(0, none.usedTicks());
        assertEquals(100, full.usedTicks());
    }

    @Test void creditUsesOnlyCompletedTicksAndMultipleCallsCannotSpendOneTickTwice() {
        CruiseCoverageBudget budget = new CruiseCoverageBudget(3);
        assertFalse(budget.tryAcquire());
        for (int tick = 0; tick < 100; tick++) budget.nextTick();
        assertTrue(budget.tryAcquire());
        assertFalse(budget.tryAcquire());
        budget.nextTick(); assertTrue(budget.tryAcquire());
        budget.nextTick(); assertTrue(budget.tryAcquire());
        budget.nextTick(); assertFalse(budget.tryAcquire());
        assertEquals(3, budget.usedTicks());
    }

    @Test void differentFlightsHaveIndependentBudgets() {
        CruiseCoverageBudget first = new CruiseCoverageBudget(3);
        for (int tick = 0; tick < 100; tick++) first.nextTick();
        assertTrue(first.tryAcquire());
        assertFalse(new CruiseCoverageBudget(3).tryAcquire());
    }

    @Test void fractionalLimitsAndMalformedLimitsNeverCreateExtraAllowance() {
        for (double percent : new double[]{.1, 2.75, 3.3333, 99.99}) {
            CruiseCoverageBudget budget = new CruiseCoverageBudget(percent);
            long used = 0;
            for (int tick = 1; tick <= 20_000; tick++) {
                budget.nextTick(); if (budget.tryAcquire()) used++;
                assertTrue(used <= tick * percent / 100.0 + 1e-9);
            }
        }
        CruiseCoverageBudget malformed = new CruiseCoverageBudget(Double.NaN);
        malformed.nextTick(); assertFalse(malformed.tryAcquire());
    }
}
