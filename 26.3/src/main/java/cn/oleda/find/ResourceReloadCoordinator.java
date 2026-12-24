package cn.oleda.find;

import cn.oleda.find.mixin.LoadingOverlayAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LoadingOverlay;

/** Coalesces resource generations without overlapping vanilla reload or recovery. */
public final class ResourceReloadCoordinator {
    private static Reload inFlight;
    private static Reload queued;
    private static boolean completing;

    private ResourceReloadCoordinator() {
    }

    public static CompletableFuture<Void> request(Minecraft minecraft) {
        Objects.requireNonNull(minecraft, "minecraft");
        if (minecraft.isSameThread()) return request(new MinecraftReload(minecraft));
        var result = new CompletableFuture<Void>();
        minecraft.execute(() -> {
            try {
                request(minecraft).whenComplete((ignored, error) -> complete(result, error));
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    public static void tick(Minecraft minecraft) {
        Objects.requireNonNull(minecraft, "minecraft");
        if (!minecraft.isSameThread()) throw new IllegalStateException("Resource reload tick must run on the client");
        tick();
    }

    /** The native boundary is shared by the Minecraft adapter and controlled reload tests. */
    interface ReloadBoundary extends Supplier<CompletableFuture<Void>> {
        default CompletableFuture<?> overlayReload() {
            return null;
        }
    }

    static synchronized CompletableFuture<Void> request(Supplier<CompletableFuture<Void>> reload) {
        Objects.requireNonNull(reload, "reload");
        ReloadBoundary boundary = reload instanceof ReloadBoundary nativeReload ? nativeReload : reload::get;
        long generation = CloudUiAssets.generation();
        if (inFlight != null && generation == inFlight.generation && queued == null) return inFlight.result;
        if (inFlight != null || queued != null || completing) {
            if (queued == null) queued = new Reload(boundary, generation);
            // Old builders cannot see later publications. One following pass uses
            // the latest boundary and generation, including requests during completion.
            queued.boundary = boundary;
            queued.generation = generation;
            return queued.result;
        }
        inFlight = new Reload(boundary, generation);
        startIfIdle(inFlight);
        return inFlight.result;
    }

    static synchronized void tick() {
        if (completing) return;
        if (inFlight == null) {
            if (queued != null) {
                inFlight = queued;
                queued = null;
                startIfIdle(inFlight);
            }
            return;
        }
        Reload current = inFlight;
        if (!current.started) {
            startIfIdle(current);
            return;
        }
        // Observe replacement/rollback overlays without starting our own reload.
        if (observeOverlay(current)) return;
        Throwable failure = current.invocationFailure;
        for (Observed nativeReload : current.nativeReloads) {
            if (!nativeReload.done) return;
            if (failure == null) failure = nativeReload.failure;
        }
        if (current.raw != null && current.raw.done) {
            if (failure == null) failure = current.raw.failure;
        } else if (failure == null) {
            return;
        }
        // Vanilla's original raw future can remain pending forever on failure.
        // All observed native work and overlays have now left, so recovery is safe.
        inFlight = null;
        completing = true;
        try {
            complete(current.result, failure);
        } finally {
            completing = false;
        }
        // A queued pass is deliberately started by the NEXT client tick only.
    }

    private static void startIfIdle(Reload reload) {
        // Calling vanilla with an existing LoadingOverlay enters pendingReload,
        // whose raw future does not identify the native work we need to observe.
        if (reload.boundary.overlayReload() != null) return;
        reload.started = true;
        try {
            reload.raw = new Observed(Objects.requireNonNull(reload.boundary.get(), "reload future"));
        } catch (RuntimeException failure) {
            reload.invocationFailure = failure;
        } finally {
            // Capture the initial native future before a failure can replace its
            // overlay with rollback between this call and the first client tick.
            observeOverlay(reload);
        }
    }

    private static boolean observeOverlay(Reload reload) {
        CompletableFuture<?> future = reload.boundary.overlayReload();
        if (future == null) return false;
        for (Observed observed : reload.nativeReloads) {
            if (observed.future == future) return true;
        }
        reload.nativeReloads.add(new Observed(future));
        return true;
    }

    private static void complete(CompletableFuture<Void> result, Throwable error) {
        if (error == null) result.complete(null);
        else result.completeExceptionally(error);
    }

    private static final class Reload {
        final CompletableFuture<Void> result = new CompletableFuture<>();
        final List<Observed> nativeReloads = new ArrayList<>();
        ReloadBoundary boundary;
        long generation;
        boolean started;
        Observed raw;
        Throwable invocationFailure;

        Reload(ReloadBoundary boundary, long generation) {
            this.boundary = boundary;
            this.generation = generation;
        }
    }

    private static final class Observed {
        final CompletableFuture<?> future;
        Throwable failure;
        volatile boolean done;

        Observed(CompletableFuture<?> future) {
            this.future = future;
            future.whenComplete((ignored, error) -> {
                // Worker callbacks only publish an outcome; never complete callers
                // or reenter Minecraft here. The volatile flag publishes failure.
                failure = error;
                done = true;
            });
        }
    }

    private record MinecraftReload(Minecraft minecraft) implements ReloadBoundary {
        @Override
        public CompletableFuture<Void> get() {
            return minecraft.reloadResourcePacks();
        }

        @Override
        public CompletableFuture<?> overlayReload() {
            var overlay = minecraft.gui.overlay();
            return overlay instanceof LoadingOverlay loading
                    ? ((LoadingOverlayAccess) loading).oleda$reload().done() : null;
        }
    }

    static synchronized void resetForTests() {
        inFlight = null;
        queued = null;
        completing = false;
    }
}
