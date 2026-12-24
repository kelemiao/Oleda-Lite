package cn.oleda.find;

import java.io.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorldgenCompressionTest {
    private InputStream fixture(String extension) {
        return getClass().getResourceAsStream("/compression/worldgen.json." + extension);
    }
    @Test void loadsXzAndRetainsTheExactLegacyGzipQueryResults() throws Exception {
        var legacy = WorldgenData.load(fixture("gz"));
        var compact = WorldgenData.load(fixture("xz"));
        assertEquals(1, compact.totalStructures());
        assertEquals(legacy.allStructures(), compact.allStructures());
        assertEquals(legacy.allSets(), compact.allSets());
        assertEquals(legacy.allBiomeIds(), compact.allBiomeIds());
        assertEquals(legacy.exportedLabels(), compact.exportedLabels());
        assertEquals(legacy.structuresOfId("minecraft:village"), compact.structuresOfId("minecraft:village"));
    }
    @Test void rejectsAnOversizedDictionaryBeforeAllocatingIt() throws Exception {
        try(var in=getClass().getResourceAsStream("/compression/worldgen-oversized-dictionary.xz")) {
            assertThrows(IOException.class,()->WorldgenData.load(in));
        }
    }
    @Test void rejectsTruncatedOrCorruptedCompressedData() throws Exception {
        byte[] data;
        try(var in=fixture("xz")) { data=in.readAllBytes(); }
        byte[] truncated=java.util.Arrays.copyOf(data,data.length/2);
        assertThrows(IOException.class,()->WorldgenData.load(new ByteArrayInputStream(truncated)));
        data[data.length/2] ^= 1;
        assertThrows(IOException.class,()->WorldgenData.load(new ByteArrayInputStream(data)));
    }
}
