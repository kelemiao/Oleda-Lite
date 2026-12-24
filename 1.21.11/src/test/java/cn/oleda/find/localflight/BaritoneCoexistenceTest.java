package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BaritoneCoexistenceTest {

    @Test
    void ignoresExternalPatherWhenNoConflictingModIsLoaded() {
        AtomicBoolean probed = new AtomicBoolean();

        boolean pathing = BaritoneCoexistence.externalPathing(false, () -> {
            probed.set(true);
            return true;
        });

        assertFalse(pathing);
        assertFalse(probed.get(), "external Baritone must not be inspected when its mod is absent");
    }

    @Test
    void reportsPathingWhenExternalBaritoneOwnsMovement() {
        assertTrue(BaritoneCoexistence.externalPathing(true, () -> true));
    }

    @Test
    void failedExternalProbeDoesNotBlockOledaForever() {
        BooleanSupplier brokenProbe = () -> {
            throw new IllegalStateException("external bridge unavailable");
        };

        assertFalse(BaritoneCoexistence.externalPathing(true, brokenProbe));
    }
}
