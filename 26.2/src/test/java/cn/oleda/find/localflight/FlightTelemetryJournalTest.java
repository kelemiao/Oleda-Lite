package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The telemetry journal: one handle for a whole session, one open/close per line outside one. */
class FlightTelemetryJournalTest {
    @TempDir
    Path dir;

    private static void session(boolean active) throws Exception {
        Field field = FlightTelemetry.class.getDeclaredField("sessionActive");
        field.setAccessible(true);
        field.setBoolean(null, active);
    }

    private static boolean handleOpen() throws Exception {
        Field field = FlightTelemetry.class.getDeclaredField("writer");
        field.setAccessible(true);
        return field.get(null) != null;
    }

    private void idle() throws Exception {
        session(false);
        FlightTelemetry.closeWriter();
    }

    @Test
    void outsideASessionEachLineOpensAndClosesTheFile() throws Exception {
        idle();
        Path file = dir.resolve("oleda").resolve("flight-telemetry.jsonl");
        FlightTelemetry.appendLine(file, "a" + System.lineSeparator());
        FlightTelemetry.appendLine(file, "b" + System.lineSeparator());
        assertFalse(handleOpen());
        assertEquals(List.of("a", "b"), Files.readAllLines(file));
        Files.delete(file);   // nothing holds the file any more
    }

    @Test
    void aSessionKeepsOneHandleAndEveryLineIsOnDiskAtOnce() throws Exception {
        idle();
        Path file = dir.resolve("flight-telemetry.jsonl");
        session(true);
        try {
            FlightTelemetry.appendLine(file, "a" + System.lineSeparator());
            assertTrue(handleOpen());
            assertEquals("a" + System.lineSeparator(), Files.readString(file));
            FlightTelemetry.appendLine(file, "b" + System.lineSeparator());
            assertEquals("a" + System.lineSeparator() + "b" + System.lineSeparator(), Files.readString(file));
            FlightTelemetry.closeWriter();
            assertFalse(handleOpen());
        } finally {
            idle();
        }
        Files.delete(file);
    }

    @Test
    void rotationClosesTheHandleMovesTheFileAndKeepsWriting() throws Exception {
        idle();
        Path file = dir.resolve("flight-telemetry.jsonl");
        Path rotated = dir.resolve("flight-telemetry.jsonl.1");
        char[] big = new char[200_000];
        java.util.Arrays.fill(big, 'x');
        String line = new String(big) + System.lineSeparator();
        session(true);
        try {
            for (int i = 0; i < 11; i++) FlightTelemetry.appendLine(file, line);   // 2.2 MB > 2 MiB limit
            FlightTelemetry.appendLine(file, "after" + System.lineSeparator());
            assertTrue(Files.size(rotated) > 2L * 1024 * 1024);
            assertEquals("after" + System.lineSeparator(), Files.readString(file));
            assertTrue(handleOpen(), "the session reopens its handle after rotating");
            FlightTelemetry.closeWriter();
        } finally {
            idle();
        }
        Files.delete(file);
        Files.delete(rotated);
    }

    @Test
    void aLineThatCannotBeWrittenLeavesNoHandleBehind() throws Exception {
        idle();
        Path blocker = dir.resolve("not-a-directory");
        Files.writeString(blocker, "file");
        Path file = blocker.resolve("flight-telemetry.jsonl");
        session(true);
        try {
            assertThrows(IOException.class, () -> FlightTelemetry.appendLine(file, "a\n"));
            assertFalse(handleOpen());
        } finally {
            idle();
        }
    }
}
