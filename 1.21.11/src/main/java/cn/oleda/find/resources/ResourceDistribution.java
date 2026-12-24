package cn.oleda.find.resources;

import com.google.gson.*;
import java.net.URI;
import java.util.*;

/** Parses only the optional distribution within already signature-verified waypoint metadata. */
public final class ResourceDistribution {
    private ResourceDistribution() {}
    public record Combined(ResourceDownloadCache.Manifest download, int structureVersion, String structureSha256,
                           int waypointVersion, String waypointSha256, String waypointResourceHash,
                           String uiAssetsSha256) {}

    public static Optional<Combined> combinedFromSigned(JsonObject document) {
        if (!document.has("combinedDistribution")) return Optional.empty();
        try {
            JsonObject release = document.getAsJsonObject("combinedDistribution");
            int waypointVersion = Math.toIntExact(integer(release, "waypointVersion"));
            long currentVersion = integer(document, "version");
            String waypointHash = string(release, "waypointSha256");
            String waypointResourceHash = string(release, "waypointResourceHash");
            int format = Math.toIntExact(integer(release, "format"));
            if (format != 1 && format != 2 || waypointVersion < 1 || waypointVersion > currentVersion
                    || !waypointHash.matches("[a-f0-9]{64}") || !waypointResourceHash.matches("[a-f0-9]{64}")
                    || (waypointVersion == currentVersion && (!waypointHash.equals(string(document, "packageSha256"))
                        || !waypointResourceHash.equals(string(document, "resourceHash")))))
                throw new IllegalArgumentException("Combined resource metadata mismatch");
            int structureVersion = Math.toIntExact(integer(release, "structureVersion"));
            String structureHash = string(release, "structureSha256");
            String uiAssetsHash = format == 2 ? string(release, "uiAssetsSha256") : null;
            if (structureVersion < 1 || !structureHash.matches("[a-f0-9]{64}")
                    || uiAssetsHash != null && !uiAssetsHash.matches("[a-f0-9]{64}")
                    || integer(release, "bytes") < CombinedResourcePack.MIN_BYTES)
                throw new IllegalArgumentException("Invalid structure metadata");
            return Optional.of(new Combined(manifest(release,true), structureVersion, structureHash,
                    waypointVersion, waypointHash, waypointResourceHash, uiAssetsHash));
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid signed combined distribution", invalid);
        }
    }

    public static Optional<ResourceDownloadCache.Manifest> fromSigned(JsonObject document) {
        if(!document.has("distribution"))return Optional.empty();
        try {
            JsonObject distribution=document.getAsJsonObject("distribution");
            int version=Math.toIntExact(integer(distribution,"version"));
            String hash=string(distribution,"sha256");
            if(version!=integer(document,"version")||!hash.equals(string(document,"packageSha256")))
                throw new IllegalArgumentException("Resource publication does not match metadata");
            return Optional.of(manifest(distribution,false));
        }catch(RuntimeException invalid) {throw new IllegalArgumentException("Invalid signed resource distribution");}
    }
    public static Optional<ResourceDownloadCache.Manifest> fontsFromSigned(JsonObject document) {
        if (!document.has("fontDistribution")) return Optional.empty();
        try {
            return Optional.of(manifest(document.getAsJsonObject("fontDistribution"), false));
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid signed font distribution", invalid);
        }
    }
    private static ResourceDownloadCache.Manifest manifest(JsonObject distribution,boolean allowVolumes) {
        var full=new ResourceDownloadCache.Manifest(Math.toIntExact(integer(distribution,"version")),
                integer(distribution,"bytes"),string(distribution,"sha256"),sources(distribution,allowVolumes));
        if(!distribution.has("delta"))return full;
        try {
            JsonObject delta=distribution.getAsJsonObject("delta");
            var update=new ResourceDownloadCache.Delta(string(delta,"baseSha256"),integer(delta,"baseBytes"),
                    string(delta,"targetSha256"),integer(delta,"targetBytes"),string(delta,"patchSha256"),
                    integer(delta,"patchBytes"),string(delta,"codec"),sources(delta,false));
            return new ResourceDownloadCache.Manifest(full.version(),full.bytes(),full.sha256(),full.sources(),update);
        }catch(RuntimeException invalidOptionalDelta) {
            // Old/full releases remain usable when an optional delta is missing, malformed, or unsupported.
            return full;
        }
    }
    private static List<ResourceDownloadCache.Source> sources(JsonObject distribution,boolean allowVolumes) {
        var sources = new ArrayList<ResourceDownloadCache.Source>();
        JsonArray entries = distribution.getAsJsonArray("sources");
        if (entries.size() > 6) throw new IllegalArgumentException("Too many resource sources");
        for (JsonElement entry : entries) {
            JsonObject source = entry.getAsJsonObject();
            String name=string(source,"name");
            if(allowVolumes&&source.has("parts")){
                var entriesForSource=source.getAsJsonArray("parts");
                if(entriesForSource.size()<2||entriesForSource.size()>16||source.has("url"))
                    throw new IllegalArgumentException("Invalid volume list");
                var parts=new ArrayList<ResourceDownloadCache.Part>();
                for(var element:entriesForSource){
                    var part=element.getAsJsonObject();
                    parts.add(new ResourceDownloadCache.Part(string(part,"file"),url(part),integer(part,"bytes"),string(part,"sha256")));
                }
                sources.add(new ResourceDownloadCache.Source(name,parts.getFirst().url(),parts));
            }else sources.add(new ResourceDownloadCache.Source(name,url(source)));
        }
        return sources;
    }
    private static URI url(JsonObject source){
        URI uri=URI.create(string(source,"url"));
        if(!ResourceDownloadCache.isProductionUri(uri)||uri.getRawQuery()!=null)
            throw new IllegalArgumentException("Invalid resource URL");
        return uri;
    }
    private static long integer(JsonObject object,String field) {
        JsonPrimitive value=object.getAsJsonPrimitive(field);
        if(!value.isNumber())throw new IllegalArgumentException("Expected resource integer");
        return value.getAsBigDecimal().longValueExact();
    }
    private static String string(JsonObject object,String field) {
        JsonPrimitive value=object.getAsJsonPrimitive(field);
        if(!value.isString())throw new IllegalArgumentException("Expected resource string");
        return value.getAsString();
    }
}
