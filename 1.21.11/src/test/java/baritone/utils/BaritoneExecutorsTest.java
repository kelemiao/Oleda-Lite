package baritone.utils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BaritoneExecutorsTest {
    @TempDir Path directory;

    @Test
    void exitsWithPermanentWorkerButFinishesFinalSave() throws Exception {
        Path marker = directory.resolve("saved.txt");
        String classes = Path.of(BaritoneExecutors.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + java.io.File.pathSeparator
                + Path.of(ExitProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                "-cp", classes, ExitProbe.class.getName(), marker.toString())
                .redirectErrorStream(true).redirectOutput(directory.resolve("process.log").toFile()).start();
        try {
            assertTrue(process.waitFor(6, TimeUnit.SECONDS), "Permanent cache workers prevented JVM exit");
            assertEquals(0, process.exitValue());
            assertEquals("saved", Files.readString(marker), "JVM exited before its final cache save");
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(3, TimeUnit.SECONDS);
            }
        }
    }

    public static class ExitProbe {
        public static void main(String[] args) throws Exception {
            CountDownLatch workerStarted = new CountDownLatch(1);
            BaritoneExecutors.background().execute(() -> {
                workerStarted.countDown();
                try { new CountDownLatch(1).await(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            workerStarted.await();
            // Final saves must stay alive even when submitted from a daemon caller.
            Thread caller = new Thread(() -> BaritoneExecutors.saveBeforeExit(() -> {
                try {
                    Thread.sleep(350);
                    Files.writeString(Path.of(args[0]), "saved");
                } catch (Exception e) { throw new RuntimeException(e); }
            }));
            caller.setDaemon(true);
            caller.start();
            caller.join();
        }
    }
}
