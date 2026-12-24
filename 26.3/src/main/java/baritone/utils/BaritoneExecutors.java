package baritone.utils;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Separates permanent cache workers from the final save needed before JVM exit. */
public final class BaritoneExecutors {
    private static final ThreadPoolExecutor BACKGROUND = new ThreadPoolExecutor(
            4, Integer.MAX_VALUE, 60L, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
                Thread thread = Executors.defaultThreadFactory().newThread(task);
                thread.setName("Baritone-worker-" + thread.threadId());
                thread.setDaemon(true);
                return thread;
            });

    private BaritoneExecutors() {}

    public static Executor background() {
        return BACKGROUND;
    }

    public static void saveBeforeExit(Runnable save) {
        // This finite task must finish before exit; permanent packing/autosave loops must not hold it open.
        Thread thread = new Thread(save, "Baritone-final-cache-save");
        thread.setDaemon(false);
        thread.start();
    }
}
