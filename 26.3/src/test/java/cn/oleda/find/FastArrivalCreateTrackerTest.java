package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.google.gson.JsonObject;

class FastArrivalCreateTrackerTest {
    @Test
    void oldSelfRecordCannotAcknowledgeOrOverwriteNewSubmission() {
        var tracker = new FastArrivalCreateTracker();
        var target = target(10, 64.0, 20, "minecraft:the_nether");
        tracker.begin("old", target);
        assertFalse(tracker.acceptsSelf(view("old", target)));
        assertFalse(tracker.acceptsSelf(view("other", target(11, 64.0, 20, "the_nether"))));
        assertFalse(tracker.acceptsSelf(view("other", target(10, 65.0, 20, "the_nether"))));
        assertFalse(tracker.acceptsSelf(view("other", target(10, 64.0, 20, "the_end"))));
        var current = view("new", target(10, 64.0, 20, "the_nether"));
        assertTrue(tracker.acceptsSelf(current));
        tracker.confirmed("new");
        assertFalse(tracker.acceptsSelf(view("other", target)));
        assertTrue(tracker.acceptsSelf(current));
    }

    @Test
    void discoveryCanRecoverAnOrderAfterDisconnectWithoutMatchingAnOldTarget() {
        var tracker = new FastArrivalCreateTracker();
        tracker.begin("old", target(10, null, 20, "overworld"));
        assertFalse(tracker.acceptsSelf(view("new", target(11, null, 20, "overworld"))));
        tracker.clear();
        assertTrue(tracker.acceptsSelf(view("new", target(11, null, 20, "overworld"))));
        assertFalse(tracker.acceptsSelf(new JsonObject()));
    }

    private static JsonObject target(double x, Double y, double z, String dimension) {
        var result = new JsonObject();
        result.addProperty("x", x);
        result.addProperty("z", z);
        result.addProperty("dimension", dimension);
        if (y != null) result.addProperty("y", y);
        return result;
    }

    private static JsonObject view(String id, JsonObject target) {
        var result = target.deepCopy();
        result.addProperty("requestId", id);
        return result;
    }

    @Test
    void selfConfirmationMakesBothInFlightCreateCallbacksObsolete() {
        var tracker = new FastArrivalCreateTracker();
        int first = tracker.begin();
        assertTrue(tracker.scheduleRetry(first, 1_000));
        int retry = tracker.retry(6_000);
        tracker.confirmed();
        assertFalse(tracker.isCurrent(first));
        assertFalse(tracker.isCurrent(retry));
        assertFalse(tracker.scheduleRetry(retry, 7_000));
        assertEquals(-1, tracker.retry(20_000));
    }

    @Test
    void slowSuccessfulPostDoesNotCauseADuplicateOrderAfterFiveSeconds() {
        var tracker = new FastArrivalCreateTracker();
        int first = tracker.begin();
        assertEquals(-1, tracker.retry(50_000));
        assertTrue(tracker.isCurrent(first));
    }

    @Test
    void retriesOnlyAfterAnErrorAndAtMostOnce() {
        var tracker = new FastArrivalCreateTracker();
        int first = tracker.begin();
        assertTrue(tracker.scheduleRetry(first, 1_000));
        assertEquals(-1, tracker.retry(5_999));
        int retry = tracker.retry(6_000);
        assertTrue(tracker.isCurrent(retry));
        assertFalse(tracker.isCurrent(first));
        assertFalse(tracker.scheduleRetry(retry, 7_000));
        assertEquals(-1, tracker.retry(20_000));
    }

    @Test
    void newSubmissionOrDisconnectInvalidatesOldCallbacksAndRetry() {
        var tracker = new FastArrivalCreateTracker();
        int old = tracker.begin();
        tracker.scheduleRetry(old, 1_000);
        int next = tracker.begin();
        assertFalse(tracker.isCurrent(old));
        assertFalse(tracker.scheduleRetry(old, 2_000));
        assertEquals(-1, tracker.retry(20_000));
        assertTrue(tracker.isCurrent(next));
        tracker.confirmed();
        assertFalse(tracker.isCurrent(next));
    }
}
