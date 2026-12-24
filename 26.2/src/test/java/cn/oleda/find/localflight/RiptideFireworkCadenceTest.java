package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RiptideFireworkCadenceTest {
    @Test
    void oneClickReleasesOnlyOnePreparedImpulseAndNeverStartsAutoAssist() {
        RiptideFireworkCadence cadence = new RiptideFireworkCadence(700L, 1_000L);

        assertEquals(RiptideFireworkCadence.ClickResult.RELEASE,
                cadence.onUseClick(1_000L, true));
        assertEquals(RiptideFireworkCadence.TickResult.NONE, cadence.tick(1_050L, false));
        assertFalse(cadence.autoAssistActive());
    }

    @Test
    void clickBeforeChargeIsReadyQueuesExactlyOneReleaseAtReadiness() {
        RiptideFireworkCadence cadence = new RiptideFireworkCadence(700L, 1_000L);

        assertEquals(RiptideFireworkCadence.ClickResult.QUEUE,
                cadence.onUseClick(1_000L, false));
        assertEquals(RiptideFireworkCadence.TickResult.NONE, cadence.tick(1_400L, false));
        assertEquals(RiptideFireworkCadence.TickResult.RELEASE, cadence.tick(1_500L, true));
        assertFalse(cadence.autoAssistActive());
    }

    @Test
    void clickingFasterThanTheSafeChargeWindowHandsOnlyTimingToAutoAssist() {
        RiptideFireworkCadence cadence = new RiptideFireworkCadence(700L, 1_000L);

        assertEquals(RiptideFireworkCadence.ClickResult.RELEASE,
                cadence.onUseClick(1_000L, true));
        assertEquals(RiptideFireworkCadence.ClickResult.AUTO_ASSIST,
                cadence.onUseClick(1_350L, false));
        assertTrue(cadence.autoAssistActive());
        assertEquals(RiptideFireworkCadence.TickResult.NONE, cadence.tick(1_500L, false));
        assertEquals(RiptideFireworkCadence.TickResult.RELEASE, cadence.tick(1_700L, true));
    }

    @Test
    void autoAssistExitsAfterRapidClickingStops() {
        RiptideFireworkCadence cadence = new RiptideFireworkCadence(700L, 1_000L);

        cadence.onUseClick(1_000L, true);
        cadence.onUseClick(1_200L, false);
        assertTrue(cadence.autoAssistActive());

        assertEquals(RiptideFireworkCadence.TickResult.EXIT_AUTO, cadence.tick(2_200L, false));
        assertFalse(cadence.autoAssistActive());
        assertEquals(RiptideFireworkCadence.TickResult.NONE, cadence.tick(2_250L, true));
    }

    @Test
    void clicksDuringAutoAssistCannotOverrideTheTimedReleasePhase() {
        RiptideFireworkCadence cadence = new RiptideFireworkCadence(700L, 1_000L);

        cadence.onUseClick(1_000L, true);
        cadence.onUseClick(1_300L, false);
        assertTrue(cadence.autoAssistActive());

        assertEquals(RiptideFireworkCadence.ClickResult.AUTO_ASSIST,
                cadence.onUseClick(1_990L, true));
        assertTrue(cadence.autoAssistActive());
        assertEquals(RiptideFireworkCadence.TickResult.RELEASE,
                cadence.tick(2_000L, true));
        assertEquals(RiptideFireworkCadence.TickResult.NONE,
                cadence.tick(2_010L, false));
    }

    @Test
    void returningToTheManualClickIntervalEndsAutoAssistAndRestoresClickOwnership() {
        RiptideFireworkCadence cadence = new RiptideFireworkCadence(700L, 1_000L);

        cadence.onUseClick(1_000L, true);
        assertEquals(RiptideFireworkCadence.ClickResult.AUTO_ASSIST,
                cadence.onUseClick(1_250L, false));
        assertTrue(cadence.autoAssistActive());

        assertEquals(RiptideFireworkCadence.ClickResult.RELEASE,
                cadence.onUseClick(1_951L, true));
        assertFalse(cadence.autoAssistActive());
    }

    @Test
    void autoAssistEndsOnlyAfterAQuietWindowAndThenTheNextClickIsManualAgain() {
        RiptideFireworkCadence cadence = new RiptideFireworkCadence(700L, 1_000L);

        cadence.onUseClick(1_000L, true);
        cadence.onUseClick(1_250L, false);
        cadence.onUseClick(1_900L, false);
        assertTrue(cadence.autoAssistActive());

        assertEquals(RiptideFireworkCadence.TickResult.EXIT_AUTO,
                cadence.tick(2_900L, false));
        assertFalse(cadence.autoAssistActive());
        assertEquals(RiptideFireworkCadence.ClickResult.RELEASE,
                cadence.onUseClick(4_000L, true));
    }

    @Test
    void minimumVanillaRiptideReleaseIntervalStaysManualAtTheExactBoundary() {
        RiptideFireworkCadence cadence = new RiptideFireworkCadence(
                TridentReleasePolicy.REQUIRED_RIPTIDE_USE_MS, 1_000L);

        assertEquals(RiptideFireworkCadence.ClickResult.RELEASE,
                cadence.onUseClick(1_000L, true));
        assertEquals(RiptideFireworkCadence.ClickResult.QUEUE,
                cadence.onUseClick(1_500L, false));
        assertFalse(cadence.autoAssistActive());
    }

    @Test
    void oneMillisecondBelowTheLegalReleaseIntervalStartsAutoAssist() {
        RiptideFireworkCadence cadence = new RiptideFireworkCadence(
                TridentReleasePolicy.REQUIRED_RIPTIDE_USE_MS, 1_000L);

        assertEquals(RiptideFireworkCadence.ClickResult.RELEASE,
                cadence.onUseClick(1_000L, true));
        assertEquals(RiptideFireworkCadence.ClickResult.AUTO_ASSIST,
                cadence.onUseClick(1_499L, false));
        assertTrue(cadence.autoAssistActive());
    }

    @Test
    void everyNonReleasingClickRequestsAnImmediateLocalSwing() {
        assertTrue(RiptideFireworkController.needsImmediateClickFeedback(
                RiptideFireworkCadence.ClickResult.QUEUE));
        assertTrue(RiptideFireworkController.needsImmediateClickFeedback(
                RiptideFireworkCadence.ClickResult.AUTO_ASSIST));
        assertFalse(RiptideFireworkController.needsImmediateClickFeedback(
                RiptideFireworkCadence.ClickResult.RELEASE));
    }

    @Test
    void onlyPlayerClickReleasesShowALocalSwing() {
        assertTrue(RiptideFireworkVisualPolicy.swingOnRelease(
                RiptideFireworkVisualPolicy.ReleaseTrigger.PLAYER_CLICK));
        assertFalse(RiptideFireworkVisualPolicy.swingOnRelease(
                RiptideFireworkVisualPolicy.ReleaseTrigger.AUTOMATIC_CADENCE));
    }

}
