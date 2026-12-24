package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ResourceReloadCoordinatorTest {
    @BeforeEach
    @AfterEach
    void reset() {
        ResourceReloadCoordinator.resetForTests();
        CloudUiAssets.resetForTests();
    }

    @Test
    void workerCompletionCannotFinishManagedReloadOrStartQueuedNativeReload() throws Exception {
        CompletableFuture<Void> raw = new CompletableFuture<>();
        CompletableFuture<Void> nextRaw = new CompletableFuture<>();
        int[] calls = {0};
        AtomicReference<Thread> nativeThread = new AtomicReference<>();
        AtomicReference<Thread> completionThread = new AtomicReference<>();
        Supplier<CompletableFuture<Void>> reload = () -> {
            nativeThread.set(Thread.currentThread());
            return ++calls[0] == 1 ? raw : nextRaw;
        };
        var managed = ResourceReloadCoordinator.request(reload);
        managed.whenComplete((ignored, error) -> completionThread.set(Thread.currentThread()));
        CloudUiAssets.resetForTests();
        var queued = ResourceReloadCoordinator.request(reload);

        Thread worker = new Thread(() -> raw.complete(null), "native-reload-worker");
        worker.start();
        worker.join();

        assertFalse(managed.isDone(), "native callbacks only record results until the client tick");
        assertFalse(queued.isDone());
        assertEquals(1, calls[0], "a worker must never reenter native resource reload");
        ResourceReloadCoordinator.tick();
        assertTrue(managed.isDone());
        assertSame(Thread.currentThread(), completionThread.get());
        assertEquals(1, calls[0], "queued work must wait for the following tick");
        ResourceReloadCoordinator.tick();
        assertEquals(2, calls[0]);
        assertSame(Thread.currentThread(), nativeThread.get());
        assertFalse(queued.isDone());
        nextRaw.complete(null);
        ResourceReloadCoordinator.tick();
        assertTrue(queued.isDone());
    }

    @Test
    void overlappingFontAndUiRequestsShareOneResourceReload() {
        CompletableFuture<Void> running = new CompletableFuture<>();
        int[] calls = {0};
        Supplier<CompletableFuture<Void>> reload = () -> {
            calls[0]++;
            return running;
        };

        CompletableFuture<Void> first = ResourceReloadCoordinator.request(reload);
        CompletableFuture<Void> second = ResourceReloadCoordinator.request(reload);

        assertSame(first, second);
        assertNotSame(running, first, "callers must receive the coordinator-owned future");
        assertEquals(1, calls[0]);
        running.complete(null);
        assertFalse(first.isDone());
        ResourceReloadCoordinator.tick();
        assertTrue(first.isDone());
    }

    @Test
    void resourcesPublishedDuringAnOlderReloadGetTheirOwnApplyPass() {
        CompletableFuture<Void> firstRun = new CompletableFuture<>();
        CompletableFuture<Void> secondRun = new CompletableFuture<>();
        int[] calls = {0};
        Supplier<CompletableFuture<Void>> reload = () -> ++calls[0] == 1 ? firstRun : secondRun;

        var first = ResourceReloadCoordinator.request(reload);
        CloudUiAssets.resetForTests(); // A new publication while old builders are still running.
        var second = ResourceReloadCoordinator.request(reload);
        var coalesced = ResourceReloadCoordinator.request(reload);
        assertSame(second, coalesced);
        assertEquals(1, calls[0], "native font reloads must not overlap");
        firstRun.complete(null);
        ResourceReloadCoordinator.tick();
        assertTrue(first.isDone());
        assertEquals(1, calls[0]);
        ResourceReloadCoordinator.tick();
        assertEquals(2, calls[0], "the old preparation never saw the newly downloaded fonts");
        assertFalse(second.isDone());
        secondRun.complete(null);
        ResourceReloadCoordinator.tick();
        assertTrue(second.isDone());
    }

    @Test
    void aLaterRequestStartsAfterTheSharedReloadCompletes() {
        CompletableFuture<Void> firstRun = new CompletableFuture<>();
        CompletableFuture<Void> secondRun = new CompletableFuture<>();
        int[] calls = {0};
        Supplier<CompletableFuture<Void>> reload = () -> ++calls[0] == 1 ? firstRun : secondRun;

        var first = ResourceReloadCoordinator.request(reload);
        firstRun.complete(null);
        ResourceReloadCoordinator.tick();
        var second = ResourceReloadCoordinator.request(reload);

        assertEquals(2, calls[0]);
        assertNotSame(first, second);
        assertTrue(first.isDone());
        assertFalse(second.isDone());
        secondRun.complete(null);
        ResourceReloadCoordinator.tick();
        assertTrue(second.isDone());
    }

    @Test
    void failedNativeReloadWithPermanentlyPendingRawWaitsForRollbackThenRecoversQueue() {
        NativeBoundary nativeReload = new NativeBoundary();
        CompletableFuture<Void> initial = new CompletableFuture<>();
        nativeReload.onReloadOverlay = initial;
        var managed = ResourceReloadCoordinator.request(nativeReload);
        NativeBoundary next = new NativeBoundary();
        CloudUiAssets.resetForTests();
        var queued = ResourceReloadCoordinator.request(next);
        IllegalStateException failure = new IllegalStateException("font preparation failed");

        // The initial overlay can fail and be replaced before the very first tick.
        initial.completeExceptionally(failure);
        CompletableFuture<Void> rollback = new CompletableFuture<>();
        nativeReload.currentOverlay = rollback;
        ResourceReloadCoordinator.tick();
        assertFalse(managed.isDone());
        assertFalse(queued.isDone());
        assertEquals(0, next.calls);

        rollback.complete(null);
        ResourceReloadCoordinator.tick();
        assertFalse(managed.isDone(), "a finished rollback still owns the loading overlay");
        nativeReload.currentOverlay = null;
        ResourceReloadCoordinator.tick();
        assertSame(failure, assertThrows(CompletionException.class, managed::join).getCause());
        assertFalse(nativeReload.raw.isDone(), "vanilla's raw future never completes on this path");
        assertFalse(queued.isDone());
        assertEquals(0, next.calls, "do not start another reload in the recovery tick");

        ResourceReloadCoordinator.tick();
        assertEquals(1, next.calls);
        next.raw.complete(null);
        ResourceReloadCoordinator.tick();
        assertTrue(queued.isDone());
    }

    @Test
    void departedRollbackOverlayStillMustFinishItsObservedNativeFuture() {
        NativeBoundary nativeReload = new NativeBoundary();
        CompletableFuture<Void> initial = new CompletableFuture<>();
        nativeReload.onReloadOverlay = initial;
        var managed = ResourceReloadCoordinator.request(nativeReload);
        initial.completeExceptionally(new IllegalStateException("native failure"));
        CompletableFuture<Void> rollback = new CompletableFuture<>();
        nativeReload.currentOverlay = rollback;
        ResourceReloadCoordinator.tick();
        nativeReload.currentOverlay = null;
        ResourceReloadCoordinator.tick();
        assertFalse(managed.isDone(), "leaving the overlay alone is not a native completion signal");
        rollback.complete(null);
        ResourceReloadCoordinator.tick();
        assertTrue(managed.isCompletedExceptionally());
    }

    @Test
    void existingLoadingOverlayDefersNativeInvocationUntilItLeaves() {
        NativeBoundary nativeReload = new NativeBoundary();
        CompletableFuture<Void> external = new CompletableFuture<>();
        nativeReload.currentOverlay = external;
        var managed = ResourceReloadCoordinator.request(nativeReload);
        assertSame(managed, ResourceReloadCoordinator.request(nativeReload));
        assertEquals(0, nativeReload.calls, "avoid vanilla's pendingReload branch");
        external.complete(null);
        ResourceReloadCoordinator.tick();
        assertEquals(0, nativeReload.calls);
        assertFalse(managed.isDone());
        nativeReload.currentOverlay = null;
        ResourceReloadCoordinator.tick();
        assertEquals(1, nativeReload.calls);
        nativeReload.raw.complete(null);
        ResourceReloadCoordinator.tick();
        assertTrue(managed.isDone());
    }

    @Test
    void successfulRawReloadWaitsForLoadingOverlayAndNativeCompletion() {
        NativeBoundary nativeReload = new NativeBoundary();
        CompletableFuture<Void> nativeDone = new CompletableFuture<>();
        nativeReload.onReloadOverlay = nativeDone;
        var managed = ResourceReloadCoordinator.request(nativeReload);
        nativeReload.raw.complete(null);
        ResourceReloadCoordinator.tick();
        assertFalse(managed.isDone());
        nativeReload.currentOverlay = null;
        ResourceReloadCoordinator.tick();
        assertFalse(managed.isDone());
        nativeDone.complete(null);
        ResourceReloadCoordinator.tick();
        managed.join();
    }

    @Test
    void synchronousNativeFailureWaitsForItsOverlayAndDoesNotOverlapQueuedWork() {
        NativeBoundary nativeReload = new NativeBoundary();
        nativeReload.synchronousFailure = new IllegalArgumentException("reload invocation failed");
        CompletableFuture<Void> nativeDone = new CompletableFuture<>();
        nativeReload.onReloadOverlay = nativeDone;
        var managed = ResourceReloadCoordinator.request(nativeReload);
        NativeBoundary next = new NativeBoundary();
        CloudUiAssets.resetForTests();
        var queued = ResourceReloadCoordinator.request(next);
        ResourceReloadCoordinator.tick();
        assertFalse(managed.isDone());
        assertEquals(0, next.calls);
        nativeDone.complete(null);
        nativeReload.currentOverlay = null;
        ResourceReloadCoordinator.tick();
        assertSame(nativeReload.synchronousFailure,
                assertThrows(CompletionException.class, managed::join).getCause());
        assertEquals(0, next.calls);
        ResourceReloadCoordinator.tick();
        assertEquals(1, next.calls);
        next.raw.complete(null);
        ResourceReloadCoordinator.tick();
        assertTrue(queued.isDone());
    }

    @Test
    void multipleNewGenerationsUseOneQueuedPassWithTheLatestReloadBoundary() {
        NativeBoundary first = new NativeBoundary();
        ResourceReloadCoordinator.request(first);
        CloudUiAssets.resetForTests();
        NativeBoundary superseded = new NativeBoundary();
        var queued = ResourceReloadCoordinator.request(superseded);
        CloudUiAssets.resetForTests();
        NativeBoundary latest = new NativeBoundary();
        assertSame(queued, ResourceReloadCoordinator.request(latest));
        first.raw.complete(null);
        ResourceReloadCoordinator.tick();
        assertSame(queued, ResourceReloadCoordinator.request(latest));
        assertEquals(0, latest.calls, "new requests cannot bypass the queued next-tick boundary");
        ResourceReloadCoordinator.tick();
        assertEquals(0, superseded.calls);
        assertEquals(1, latest.calls);
        latest.raw.complete(null);
        ResourceReloadCoordinator.tick();
        assertTrue(queued.isDone());
    }

    private static final class NativeBoundary implements ResourceReloadCoordinator.ReloadBoundary {
        final CompletableFuture<Void> raw = new CompletableFuture<>();
        CompletableFuture<?> currentOverlay;
        CompletableFuture<?> onReloadOverlay;
        RuntimeException synchronousFailure;
        int calls;

        @Override
        public CompletableFuture<Void> get() {
            calls++;
            currentOverlay = onReloadOverlay;
            if (synchronousFailure != null) throw synchronousFailure;
            return raw;
        }

        @Override
        public CompletableFuture<?> overlayReload() {
            return currentOverlay;
        }
    }
}
