package cn.oleda.find;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorldgenProgressTest {
    private static InputStream gzip(String json) throws IOException {
        return new ByteArrayInputStream(gzipBytes(json));
    }
    private static byte[] gzipBytes(String json) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(out)) { gzip.write(json.getBytes(StandardCharsets.UTF_8)); }
        return out.toByteArray();
    }
    @Test void reportsAppliedStructuresAndRowsWithoutInventingATotal() throws Exception {
        var events = new ArrayList<WorldgenData.LoadProgress>();
        var data = WorldgenData.load(gzip("""
                {"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},
                 "structures":[{"id":"minecraft:village_plains","set":"minecraft:villages","x":1,"z":2},
                               {"id":"minecraft:village_desert","set":"minecraft:villages","x":3,"z":4}],
                 "biomes":{"inner":{"bounds":{"minX":0,"minZ":0,"maxX":0,"maxZ":0},
                           "step":64,"ids":["minecraft:plains"],"rows":[[0,1]]}}}
                """), events::add);
        assertEquals(2, data.totalStructures());
        assertTrue(events.stream().anyMatch(p -> p.stage() == WorldgenData.LoadStage.STRUCTURES && p.processed() == 2));
        assertTrue(events.stream().anyMatch(p -> p.stage() == WorldgenData.LoadStage.BIOMES && p.processed() == 1));
        assertTrue(events.stream().allMatch(p -> p.total() < 0));
        assertEquals(WorldgenData.LoadStage.VALIDATED, events.getLast().stage());
    }
    @Test void readingTheWholeCompressedStreamDoesNotCompleteInvalidData() throws Exception {
        var events = new ArrayList<WorldgenData.LoadProgress>();
        assertThrows(IOException.class, () -> WorldgenData.load(gzip("""
                {"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":["bad"]},"structures":[],"biomes":{}}
                """), events::add));
        assertFalse(events.stream().anyMatch(p -> p.stage() == WorldgenData.LoadStage.VALIDATED));
    }

    @Test void reportsRealCompressedInputProgressWhenTheSourceLengthIsKnown() throws Exception {
        byte[] fixture = gzipBytes("""
                {"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},
                 "structures":[{"id":"minecraft:village_plains","set":"minecraft:villages","x":1,"z":2}],
                 "biomes":{}}
                """);
        var events = new ArrayList<WorldgenData.LoadProgress>();
        java.lang.reflect.Method load = null;
        try {
            load = WorldgenData.class.getDeclaredMethod("load", InputStream.class, long.class,
                    java.util.function.Consumer.class);
        } catch (NoSuchMethodException missing) {
            // Reported below as a product behavior failure instead of a test error.
        }
        assertNotNull(load, "source-aware worldgen loading must publish byte progress");
        java.util.function.Consumer<WorldgenData.LoadProgress> sink = events::add;
        load.invoke(null, new ByteArrayInputStream(fixture), (long) fixture.length, sink);

        var source = WorldgenData.LoadProgress.class.getDeclaredMethod("sourceProcessed");
        var total = WorldgenData.LoadProgress.class.getDeclaredMethod("sourceTotal");
        assertTrue(events.stream().anyMatch(event -> {
            try {
                long processed = (long) source.invoke(event);
                long declared = (long) total.invoke(event);
                return declared == fixture.length && processed > 0 && processed <= declared;
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }), "known input length must expose monotonic source-byte progress");
    }
}
