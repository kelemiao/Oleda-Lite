package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TakeoffAbortChordTest {
    @Test
    void doesNotAbortUntilThreeCompleteChords() {
        TakeoffAbortChord chord = new TakeoffAbortChord(3);

        assertFalse(pressAndRelease(chord));
        assertFalse(pressAndRelease(chord));
        assertTrue(pressAndRelease(chord));
        assertEquals(3, chord.count());
        assertFalse(pressAndRelease(chord));
        assertEquals(3, chord.count());
    }

    @Test
    void keyRepeatWhileHeldDoesNotCountAgain() {
        TakeoffAbortChord chord = new TakeoffAbortChord(3);

        chord.pressSpace();
        chord.pressE();
        chord.pressE();
        chord.pressSpace();

        assertEquals(1, chord.count());
        assertFalse(chord.triggered());
    }

    @Test
    void nextChordRequiresBothKeysToBeReleased() {
        TakeoffAbortChord chord = new TakeoffAbortChord(3);

        chord.pressSpace();
        chord.pressE();
        chord.releaseE();
        chord.pressE();

        assertEquals(1, chord.count());
    }

    @Test
    void resetClearsPartialAndCompletedChords() {
        TakeoffAbortChord chord = new TakeoffAbortChord(3);

        chord.pressSpace();
        chord.pressE();
        chord.releaseE();
        chord.reset();

        assertEquals(0, chord.count());
        assertFalse(chord.triggered());
        assertFalse(pressAndRelease(chord));
    }

    @Test
    void acceptsEitherKeyOrder() {
        TakeoffAbortChord chord = new TakeoffAbortChord(3);

        for (int i = 0; i < 3; i++) {
            assertFalse(chord.pressE());
            assertEquals(i == 2, chord.pressSpace());
            chord.releaseSpace();
            chord.releaseE();
        }
        assertEquals(3, chord.count());
    }

    @Test
    void separateNonOverlappingKeysDoNotFormAChord() {
        TakeoffAbortChord chord = new TakeoffAbortChord(3);

        for (int i = 0; i < 5; i++) {
            chord.pressSpace();
            chord.releaseSpace();
            chord.pressE();
            chord.releaseE();
        }
        assertEquals(0, chord.count());
        assertFalse(chord.triggered());
    }

    @Test
    void inactiveTaskNeverCountsAndClearsPreviousProgress() {
        TakeoffAbortChord chord = new TakeoffAbortChord(3);
        pressAndRelease(chord);
        assertFalse(chord.keyEvent(false, true, 1));
        assertFalse(chord.keyEvent(false, false, 1));
        assertEquals(0, chord.count());

        assertFalse(chord.keyEvent(true, false, 1));
        assertEquals(0, chord.count());
    }

    @Test
    void physicalEventsIgnoreRepeatAndKeepTaskCountAcrossScreenChanges() {
        TakeoffAbortChord chord = new TakeoffAbortChord(3);
        // A repeat arriving after focus or Screen changes is not a new press.
        assertFalse(chord.keyEvent(true, true, 2));
        assertFalse(chord.keyEvent(true, false, 2));
        assertEquals(0, chord.count());

        for (int i = 0; i < 3; i++) {
            assertFalse(chord.keyEvent(true, true, 1));
            assertEquals(i == 2, chord.keyEvent(true, false, 1));
            assertFalse(chord.keyEvent(true, false, 2));
            chord.keyEvent(true, false, 0);
            chord.keyEvent(true, true, 0);
        }
        assertEquals(3, chord.count());
    }

    @Test
    void physicalChordFollowsCurrentJumpAndInventoryBindings() {
        TakeoffAbortChord chord = new TakeoffAbortChord(1);
        int jump = 75;
        int inventory = 69;

        assertFalse(chord.keyEvent(true, jump, jump, inventory, 1));
        assertTrue(chord.keyEvent(true, inventory, jump, inventory, 1));

        chord.keyEvent(true, jump, jump, inventory, 0);
        chord.keyEvent(true, inventory, jump, inventory, 0);
        assertEquals(1, chord.count());
    }

    @Test
    void hintStaysVisibleForSevenHundredMillisecondsThenFades() {
        TakeoffExitHint hint = new TakeoffExitHint();
        hint.arm(1_000L);

        assertEquals(1f, hint.alpha(1_000L));
        assertEquals(1f, hint.alpha(1_700L));
        assertTrue(hint.alpha(1_850L) > 0f);
        assertEquals(0f, hint.alpha(2_000L));
    }

    @Test
    void hintDoesNotRestartAcrossTransitAndTakeoffBlackouts() {
        TakeoffExitHint hint = new TakeoffExitHint();
        assertEquals(0f, hint.alpha(900L));
        hint.arm(1_000L);
        hint.arm(1_600L);

        assertEquals(0.5f, hint.alpha(1_850L));
        hint.arm(4_000L);
        assertEquals(0f, hint.alpha(4_000L));

        hint.reset();
        hint.arm(5_000L);
        assertEquals(1f, hint.alpha(5_000L));
    }

    private static boolean pressAndRelease(TakeoffAbortChord chord) {
        chord.pressSpace();
        boolean triggered = chord.pressE();
        chord.releaseE();
        chord.releaseSpace();
        return triggered;
    }
}
