package cn.oleda.find.resources;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResourceDistributionTest {
    @Test void fontPublicationUsesItsOwnKeyVersionAndDigestWithinSignedMetadata() {
        JsonObject doc = document();
        var fonts = doc.getAsJsonObject("distribution").deepCopy();
        fonts.addProperty("version", 7);
        fonts.addProperty("sha256", "f".repeat(64));
        fonts.getAsJsonArray("sources").get(0).getAsJsonObject().addProperty("url",
                "https://edge.olela.online/api/v1/fast-arrivals/fonts/" + "f".repeat(64) + ".oledapack");
        doc.add("fontDistribution", fonts);
        var manifest = ResourceDistribution.fontsFromSigned(doc).orElseThrow();
        assertEquals(7, manifest.version(), "font decryption uses the data-key version, not the waypoint version");
        assertEquals("f".repeat(64), manifest.sha256());
        assertEquals(98304, manifest.bytes());
        fonts.getAsJsonArray("sources").get(0).getAsJsonObject().addProperty("url", "http://example.com/fonts");
        assertThrows(IllegalArgumentException.class, () -> ResourceDistribution.fontsFromSigned(doc));
        doc.remove("fontDistribution");
        assertTrue(ResourceDistribution.fontsFromSigned(doc).isEmpty());
    }

    private JsonObject document() {
        return JsonParser.parseString("""
                {"version":14,"packageSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "distribution":{"version":14,"bytes":98304,"sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "sources":[{"name":"GitHub Releases","url":"https://github.com/kelemiao/oleda/releases/download/v14/public.oledapack"}]}}
                """).getAsJsonObject();
    }
    @Test void onlyExplicitSignedDistributionCreatesNetworkCandidates() {
        JsonObject doc=document();doc.remove("distribution");
        assertTrue(ResourceDistribution.fromSigned(doc).isEmpty());
        var manifest=ResourceDistribution.fromSigned(document()).orElseThrow();
        assertEquals(14,manifest.version());assertEquals(98304,manifest.bytes());
        assertEquals("GitHub Releases",manifest.sources().getFirst().name());
    }
    @Test void stalePublicationCannotDownloadAResourceForAnotherSignedVersionOrHash() {
        JsonObject bad=document();bad.getAsJsonObject("distribution").addProperty("version",13);
        assertThrows(IllegalArgumentException.class,()->ResourceDistribution.fromSigned(bad));
        JsonObject other=document();other.getAsJsonObject("distribution").addProperty("sha256","b".repeat(64));
        assertThrows(IllegalArgumentException.class,()->ResourceDistribution.fromSigned(other));
    }
    @Test void fractionalSizesOversizedPackagesEmptySourcesAndUnsafeUrlsAreRejected() {
        for(JsonElement value:java.util.List.of(new JsonPrimitive(0),new JsonPrimitive(268435457),new JsonPrimitive(33.5),new JsonPrimitive("98304"))) {
            JsonObject bad=document();bad.getAsJsonObject("distribution").add("bytes",value);
            assertThrows(IllegalArgumentException.class,()->ResourceDistribution.fromSigned(bad));
        }
        JsonObject empty=document();empty.getAsJsonObject("distribution").add("sources",new JsonArray());
        assertThrows(IllegalArgumentException.class,()->ResourceDistribution.fromSigned(empty));
        JsonObject http=document();http.getAsJsonObject("distribution").getAsJsonArray("sources").get(0).getAsJsonObject().addProperty("url","http://example.com/resource");
        assertThrows(IllegalArgumentException.class,()->ResourceDistribution.fromSigned(http));
    }

    private JsonObject delta() {
        return JsonParser.parseString("""
                {"baseSha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                 "baseBytes":98000,"targetSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "targetBytes":98304,"patchSha256":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                 "patchBytes":4096,"codec":"oleda-copy-add-v1",
                 "sources":[{"name":"Delta release","url":"https://example.com/v14.oledadelta"}]}
                """).getAsJsonObject();
    }

    @Test void signedDeltaIsOptionalAndBoundToTheCompleteTarget() {
        assertNull(ResourceDistribution.fromSigned(document()).orElseThrow().delta());
        JsonObject doc=document();
        doc.getAsJsonObject("distribution").add("delta",delta());
        var manifest=ResourceDistribution.fromSigned(doc).orElseThrow();
        var delta=manifest.delta();
        assertNotNull(delta);
        assertEquals("b".repeat(64),delta.baseSha256());
        assertEquals(98000,delta.baseBytes());
        assertEquals(manifest.sha256(),delta.targetSha256());
        assertEquals(manifest.bytes(),delta.targetBytes());
        assertEquals("c".repeat(64),delta.patchSha256());
        assertEquals(4096,delta.patchBytes());
        assertEquals("oleda-copy-add-v1",delta.codec());
        assertEquals("Delta release",delta.sources().getFirst().name());
    }

    private void assertDeltaIgnored(JsonObject doc) {
        var manifest=ResourceDistribution.fromSigned(doc).orElseThrow();
        assertNull(manifest.delta());
        assertEquals(98304,manifest.bytes());
        assertEquals("a".repeat(64),manifest.sha256());
        assertEquals(1,manifest.sources().size());
    }

    @Test void malformedOrUnboundOptionalDeltaPreservesTheValidFullDownload() {
        for(String field:java.util.List.of("baseSha256","targetSha256","patchSha256","codec")) {
            JsonObject doc=document(),delta=delta();
            delta.addProperty(field,"invalid");doc.getAsJsonObject("distribution").add("delta",delta);
            assertDeltaIgnored(doc);
        }
        for(String field:java.util.List.of("baseBytes","targetBytes","patchBytes")) {
            for(JsonElement value:java.util.List.of(new JsonPrimitive(0),new JsonPrimitive(268435457),
                    new JsonPrimitive(12.5),new JsonPrimitive("4096"))) {
                JsonObject doc=document(),delta=delta();
                delta.add(field,value);doc.getAsJsonObject("distribution").add("delta",delta);
                assertDeltaIgnored(doc);
            }
        }
        for(String field:java.util.List.of("targetSha256","targetBytes","sources")) {
            JsonObject doc=document(),delta=delta();
            if(field.equals("targetSha256"))delta.addProperty(field,"d".repeat(64));
            else if(field.equals("targetBytes"))delta.addProperty(field,98303);
            else delta.add(field,new JsonArray());
            doc.getAsJsonObject("distribution").add("delta",delta);
            assertDeltaIgnored(doc);
        }
        JsonObject doc=document(),delta=delta();
        delta.getAsJsonArray("sources").get(0).getAsJsonObject().addProperty("url","http://example.com/patch");
        doc.getAsJsonObject("distribution").add("delta",delta);
        assertDeltaIgnored(doc);
    }

    @Test void olr2RequiresAValidCloudUiComponentDigest() {
        JsonObject doc = JsonParser.parseString("""
                {"version":14,"packageSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "resourceHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                 "combinedDistribution":{"format":2,"version":15,"bytes":98304,
                 "sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "waypointVersion":14,"waypointSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "waypointResourceHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                 "structureVersion":3,"structureSha256":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                 "uiAssetsSha256":"dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
                 "sources":[{"name":"GitHub Releases","url":"https://github.com/kelemiao/oleda/releases/download/v15/public.oledapack"}]}}
                """).getAsJsonObject();
        var combined = ResourceDistribution.combinedFromSigned(doc).orElseThrow();
        assertEquals("d".repeat(64), combined.uiAssetsSha256());
        JsonObject missing = doc.deepCopy();
        missing.getAsJsonObject("combinedDistribution").remove("uiAssetsSha256");
        assertThrows(IllegalArgumentException.class, () -> ResourceDistribution.combinedFromSigned(missing));
        JsonObject malformed = doc.deepCopy();
        malformed.getAsJsonObject("combinedDistribution").addProperty("uiAssetsSha256", "not-a-digest");
        assertThrows(IllegalArgumentException.class, () -> ResourceDistribution.combinedFromSigned(malformed));
    }
}
