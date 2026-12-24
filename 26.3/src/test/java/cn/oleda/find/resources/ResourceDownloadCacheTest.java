package cn.oleda.find.resources;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.io.OutputStream;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class ResourceDownloadCacheTest {
    @TempDir Path temp;
    private static final byte[] BODY = new byte[96 * 1024];
    static { new Random(17).nextBytes(BODY); }
    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    /** 比探测样本还大的包:探测只看得到开头那一段,坏字节留在样本之外。 */
    private static byte[] largerThanProbe(int extra) {
        byte[] bytes=new byte[ResourceDownloadCache.PROBE_BYTES+extra];new Random(23).nextBytes(bytes);return bytes;
    }
    private ResourceDownloadCache cache(ResourceDownloadCache.Source... sources) throws Exception {
        return cache(14, sources);
    }
    private ResourceDownloadCache cache(int version, ResourceDownloadCache.Source... sources) throws Exception {
        return cache(BODY, version, sources);
    }
    private ResourceDownloadCache cache(byte[] body, ResourceDownloadCache.Source... sources) throws Exception {
        return cache(body, 14, sources);
    }
    private ResourceDownloadCache cache(byte[] body,int version,ResourceDownloadCache.Source... sources) throws Exception {
        return new ResourceDownloadCache(temp, new ResourceDownloadCache.Manifest(version, body.length, sha(body), List.of(sources)),
                uri -> "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost()), 800, 5_000);
    }
    private static final class Endpoint {
        final AtomicInteger probes = new AtomicInteger(), downloads = new AtomicInteger(), resumes = new AtomicInteger();
        final AtomicLong resumedFrom = new AtomicLong(-1);
        final byte[] body;
        byte[] downloadBody;
        final int delay, status;
        boolean chunked, ignoresRange, wrongRange;   // wrongRange:续传请求回一段起点不对的应答
        int trickleBytes, trickleMillis;   // 模拟「连得上、传得慢」
        Endpoint(byte[] body, int delay, int status) { this.body=body;this.delay=delay;this.status=status; }
    }
    private static final class Server implements AutoCloseable {
        final HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final ExecutorService workers = Executors.newCachedThreadPool(r -> { var t=new Thread(r);t.setDaemon(true);return t; });
        final Map<String,Endpoint> endpoints = new HashMap<>();
        Server() throws Exception { http.setExecutor(workers);http.start(); }
        ResourceDownloadCache.Source source(String path, byte[] body, int probeDelay, int status) {
            Endpoint endpoint=new Endpoint(body,probeDelay,status);endpoints.put(path,endpoint);
            http.createContext(path, exchange -> {
                String range=exchange.getRequestHeaders().getFirst("Range");
                boolean probe=range!=null&&!range.endsWith("-");        // bytes=0-1023:探测样本
                long from=range!=null&&range.endsWith("-")?Long.parseLong(range.substring("bytes=".length(),range.length()-1)):-1;
                boolean resume=from>=0&&!endpoint.ignoresRange;         // bytes=N-:从断点接着给
                if(probe)endpoint.probes.incrementAndGet();
                else {
                    endpoint.downloads.incrementAndGet();
                    if(from>=0){endpoint.resumes.incrementAndGet();endpoint.resumedFrom.set(from);}
                }
                try {
                    if(probe)Thread.sleep(endpoint.delay);
                    if(endpoint.status!=200) { exchange.sendResponseHeaders(endpoint.status,-1);return; }
                    byte[] content=!probe&&endpoint.downloadBody!=null?endpoint.downloadBody:body;
                    int size=probe?Math.min(ResourceDownloadCache.PROBE_BYTES,content.length):content.length;
                    if(probe&&!endpoint.ignoresRange)exchange.getResponseHeaders().set("Content-Range","bytes 0-"+(size-1)+"/"+body.length);
                    int at=0;
                    if(resume) {
                        size-=from;
                        exchange.getResponseHeaders().set("Content-Range","bytes "+(endpoint.wrongRange?0:from)+"-"+(body.length-1)+"/"+body.length);
                        if(!endpoint.wrongRange)at=(int)from;
                    }
                    boolean partial=probe&&!endpoint.ignoresRange||resume;
                    exchange.sendResponseHeaders(partial?206:200,endpoint.chunked&&!partial?0:size);
                    OutputStream out=exchange.getResponseBody();
                    int end=at+size;
                    while(at<end) {
                        int step=endpoint.trickleBytes>0?Math.min(endpoint.trickleBytes,end-at):end-at;
                        out.write(content,at,step);out.flush();
                        at+=step;
                        if(endpoint.trickleMillis>0&&at<end)Thread.sleep(endpoint.trickleMillis);
                    }
                } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
                catch(IOException ignored) { /* Clients close bounded probes and cancelled downloads. */ }
                finally { exchange.close(); }
            });
            return new ResourceDownloadCache.Source(path,uri(path));
        }
        URI uri(String path) { return URI.create("http://127.0.0.1:"+http.getAddress().getPort()+path); }
        @Override public void close() { http.stop(0);workers.shutdownNow(); }
    }
    @Test void quickestValidProbeSelectsOnlyOneFullDownload() throws Exception {
        try(var server=new Server()) {
            var slow=server.source("/slow",BODY,500,200);
            var fast=server.source("/fast",BODY,0,200);
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            Path result=cache(slow,fast).ensure(()->true,events::add);
            assertArrayEquals(BODY,Files.readAllBytes(result));
            assertEquals(0,server.endpoints.get("/slow").downloads.get());
            assertEquals(1,server.endpoints.get("/fast").downloads.get());
            assertTrue(events.stream().anyMatch(p->p.stage()==ResourceDownloadCache.Stage.DOWNLOADING && p.completed()>0 && p.total()==BODY.length));
            assertEquals(ResourceDownloadCache.Stage.READY,events.getLast().stage());
        }
    }
    @Test void higherThroughputWinsEvenWhenAnotherSourceAnswersFirst() throws Exception {
        try(var server=new Server()) {
            // 连得早但每 4 KB 要等 15 ms:整包要 0.36 秒以上。另一个来源晚 150 ms 才应答,但随后一下就传完。
            var slowTransfer=server.source("/slow-transfer",BODY,0,200);
            server.endpoints.get("/slow-transfer").trickleBytes=4*1024;server.endpoints.get("/slow-transfer").trickleMillis=15;
            var fastTransfer=server.source("/fast-transfer",BODY,150,200);
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            Path result=cache(slowTransfer,fastTransfer).ensure(()->true,events::add);
            assertArrayEquals(BODY,Files.readAllBytes(result));
            assertEquals(0,server.endpoints.get("/slow-transfer").downloads.get());
            assertEquals(1,server.endpoints.get("/fast-transfer").downloads.get());
            assertTrue(events.stream().anyMatch(p->p.source().equals("/fast-transfer")
                    &&p.stage()==ResourceDownloadCache.Stage.DOWNLOADING&&p.completed()==BODY.length));
        }
    }
    @Test void rankingProjectsWhoFinishesTheWholeFileFirst() {
        var slow=sample("slow",100L*1024*1024,1024*1024L,10);
        var fast=sample("fast",100L*1024*1024,20L*1024*1024,500);
        var broken=new ResourceDownloadCache.Sample(new ResourceDownloadCache.Source("broken",
                URI.create("https://example.com/broken")),0,0,0,0,0,new IOException("HTTP 404"));
        var unmeasured=sample("unmeasured",1,0,Long.MAX_VALUE);
        var samples=new ArrayList<>(List.of(slow,broken,fast,unmeasured));
        ResourceDownloadCache.rank(samples);
        assertEquals(List.of("fast","slow","broken","unmeasured"),samples.stream().map(sample->sample.source().name()).toList());
    }
    private static ResourceDownloadCache.Sample sample(String name,long unitBytes,long bytesPerSecond,long responseMillis) {
        return new ResourceDownloadCache.Sample(new ResourceDownloadCache.Source(name,URI.create("https://example.com/"+name)),
                unitBytes,bytesPerSecond,responseMillis,0,0,null);
    }
    @Test void aSlowResponderIsNotWaitedForButStaysTheLastFallback() throws Exception {
        try(var server=new Server()) {
            var late=server.source("/late",BODY,3_000,200);
            var quick=server.source("/quick",BODY,0,200);
            var dead=server.source("/dead",BODY,0,404);
            server.endpoints.get("/quick").downloadBody=Arrays.copyOf(BODY,BODY.length-1);   // 整包长度不对:这个来源下不成
            var cache=new ResourceDownloadCache(temp,new ResourceDownloadCache.Manifest(14,BODY.length,sha(BODY),List.of(quick,dead,late)),
                    uri->"http".equals(uri.getScheme())&&"127.0.0.1".equals(uri.getHost()),6_000,8_000);
            long start=System.nanoTime();
            assertArrayEquals(BODY,Files.readAllBytes(cache.ensure(()->true,p->{})));
            long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            assertTrue(elapsed<2_900,"没测完的来源不该被等出来,实际 "+elapsed+" ms");
            assertEquals(1,server.endpoints.get("/quick").downloads.get());
            assertEquals(1,server.endpoints.get("/late").downloads.get());   // 排在最后,但前面都不成时仍然轮到它
            assertEquals(0,server.endpoints.get("/dead").downloads.get());   // 探测就不合格的来源:不试
        }
    }
    @Test void aBurstyStartIsNotMistakenForAFastSource() throws Exception {
        byte[] pack=largerThanProbe(400_000);
        try(var server=new Server()) {
            // 开头一次就给 64 KB,之后每 64 KB 等 15 ms:只看开头一小段,会以为它很快。
            var bursty=server.source("/bursty",pack,0,200);
            server.endpoints.get("/bursty").trickleBytes=64*1024;server.endpoints.get("/bursty").trickleMillis=15;
            var steady=server.source("/steady",pack,100,200);
            assertArrayEquals(pack,Files.readAllBytes(cache(pack,bursty,steady).ensure(()->true,p->{})));
            assertEquals(0,server.endpoints.get("/bursty").downloads.get());
            assertEquals(1,server.endpoints.get("/steady").downloads.get());
        }
    }
    @Test void aServerThatAnswersTheWrongRangeIsNotTrusted() throws Exception {
        try(var server=new Server()) {
            var source=server.source("/liar",BODY,0,200);server.endpoints.get("/liar").wrongRange=true;
            Files.write(temp.resolve(sha(BODY)+".part"),Arrays.copyOf(BODY,40_000));
            assertArrayEquals(BODY,Files.readAllBytes(cache(source).ensure(()->true,p->{})));
            assertEquals(2,server.endpoints.get("/liar").downloads.get());   // 续传的应答对不上:不信,从头下
            assertNoPartFiles();
        }
    }
    @Test void corruptWinningDownloadFailsOverWithoutAcceptingItsBytes() throws Exception {
        byte[] pack=largerThanProbe(200_000);
        byte[] corrupt=pack.clone();corrupt[corrupt.length-1]^=1;
        try(var server=new Server()) {
            var bad=server.source("/corrupt",corrupt,0,200);
            var good=server.source("/good",pack,250,200);
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            assertArrayEquals(pack,Files.readAllBytes(cache(pack,bad,good).ensure(()->true,events::add)));
            assertEquals(1,server.endpoints.get("/corrupt").downloads.get());
            assertEquals(1,server.endpoints.get("/good").downloads.get());
            assertEquals(0,server.endpoints.get("/good").resumes.get());   // 坏包的字节不接着用
            assertTrue(events.stream().anyMatch(p->p.source().equals("/good")&&p.stage()==ResourceDownloadCache.Stage.DOWNLOADING&&p.completed()==0));
            assertNoPartFiles();
        }
    }
    @Test void verifiesEachVolumeAndFallsBackWhenSecondVolumeIsCorrupt() throws Exception {
        byte[] first=Arrays.copyOfRange(BODY,0,45000), second=Arrays.copyOfRange(BODY,45000,BODY.length);
        try(var server=new Server()) {
            var a=server.source("/a",first,0,200);
            var b=server.source("/b",second,0,200);
            var mirror=server.source("/whole",BODY,250,200);
            var split=new ResourceDownloadCache.Source("Gitee volumes",a.url(),List.of(
                    new ResourceDownloadCache.Part("public.oledapack.001",a.url(),first.length,sha(first)),
                    new ResourceDownloadCache.Part("public.oledapack.002",b.url(),second.length,sha(second))));
            byte[] corrupt=second.clone();corrupt[corrupt.length-1]^=1;
            server.endpoints.get("/b").downloadBody=corrupt;
            assertArrayEquals(BODY,Files.readAllBytes(cache(split,mirror).ensure(()->true,p->{})));
            assertEquals(1,server.endpoints.get("/b").downloads.get());
            assertEquals(1,server.endpoints.get("/whole").downloads.get());
            assertNoPartFiles();
            Files.delete(temp.resolve(sha(BODY)+".oledapack"));
            server.endpoints.get("/b").downloadBody=null;
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            assertArrayEquals(BODY,Files.readAllBytes(cache(split).ensure(()->true,events::add)));
            assertTrue(events.stream().anyMatch(p->p.stage()==ResourceDownloadCache.Stage.DOWNLOADING
                    &&p.completed()==BODY.length&&p.total()==BODY.length&&p.task().contains("2/2")));
            Path output=temp.resolve("manual.oledapack");
            Files.write(temp.resolve(split.parts().get(0).file()),first);
            Files.write(temp.resolve(split.parts().get(1).file()),second);
            events.clear();
            ResourceDownloadCache.assembleLocal(temp,output,split.parts(),()->true,events::add);
            assertArrayEquals(BODY,Files.readAllBytes(output));
            assertTrue(events.stream().allMatch(p->p.stage()==ResourceDownloadCache.Stage.MERGING&&p.total()==BODY.length));
            assertEquals(0,events.getFirst().completed());
            assertEquals(BODY.length,events.getLast().completed());
        }
    }
    @Test void unknownLengthAndIgnoredRangeStillRequireExactBytesAndHash() throws Exception {
        try(var server=new Server()) {
            var source=server.source("/chunked",BODY,0,200);
            server.endpoints.get("/chunked").chunked=true;
            server.endpoints.get("/chunked").ignoresRange=true;
            assertArrayEquals(BODY,Files.readAllBytes(cache(source).ensure(()->true,p->{})));
            assertEquals(1,server.endpoints.get("/chunked").probes.get());
            assertEquals(1,server.endpoints.get("/chunked").downloads.get());
        }
    }
    @Test void nextGameVersionReusesHashCacheWithZeroNetworkRequests() throws Exception {
        try(var server=new Server()) {
            var source=server.source("/shared",BODY,0,200);
            Path first=cache(14,source).ensure(()->true,p->{});
            server.http.removeContext("/shared");
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            assertEquals(first,cache(15,source).ensure(()->true,events::add));
            assertTrue(events.stream().anyMatch(p->p.stage()==ResourceDownloadCache.Stage.CACHE_CHECK
                    &&p.completed()==BODY.length&&p.total()==BODY.length));
            assertEquals(1,server.endpoints.get("/shared").probes.get());
            assertEquals(1,server.endpoints.get("/shared").downloads.get());
        }
    }
    @Test void corruptedPersistentCacheIsRevalidatedAndReplaced() throws Exception {
        try(var server=new Server()) {
            var source=server.source("/repair",BODY,0,200);
            Path first=cache(source).ensure(()->true,p->{});Files.write(first,new byte[BODY.length]);
            assertArrayEquals(BODY,Files.readAllBytes(cache(source).ensure(()->true,p->{})));
            assertEquals(2,server.endpoints.get("/repair").downloads.get());
        }
    }
    @Test void fullChunkedResponseCannotBypassLengthLimitAfterAValidProbe() throws Exception {
        try(var server=new Server()) {
            var source=server.source("/oversized-body",BODY,0,200);
            server.endpoints.get("/oversized-body").chunked=true;
            server.endpoints.get("/oversized-body").downloadBody=new byte[BODY.length+1];
            assertThrows(IOException.class,()->cache(source).ensure(()->true,p->{}));
            assertFalse(Files.exists(temp.resolve(sha(BODY)+".oledapack")));assertNoPartFiles();
            server.endpoints.get("/oversized-body").downloadBody=Arrays.copyOf(BODY,BODY.length-1);
            assertThrows(IOException.class,()->cache(source).ensure(()->true,p->{}));
            assertFalse(Files.exists(temp.resolve(sha(BODY)+".oledapack")));assertNoPartFiles();
        }
    }
    @Test void simultaneousInstancesShareOneLockedTransfer() throws Exception {
        try(var server=new Server();var workers=Executors.newFixedThreadPool(2)) {
            var source=server.source("/once",BODY,180,200);
            var a=cache(source);var b=cache(source);
            Future<Path> first=workers.submit(()->a.ensure(()->true,p->{}));
            Future<Path> second=workers.submit(()->b.ensure(()->true,p->{}));
            assertEquals(first.get(5,TimeUnit.SECONDS),second.get(5,TimeUnit.SECONDS));
            assertEquals(1,server.endpoints.get("/once").probes.get());
            assertEquals(1,server.endpoints.get("/once").downloads.get());
        }
    }
    @Test void cancelledGenerationCannotPublishCompletedTransfer() throws Exception {
        try(var server=new Server()) {
            var source=server.source("/cancel",BODY,0,200);var active=new AtomicBoolean(true);
            assertThrows(IOException.class,()->cache(source).ensure(active::get,p->{
                if(p.stage()==ResourceDownloadCache.Stage.VERIFYING)active.set(false);
            }));
            assertFalse(Files.exists(temp.resolve(sha(BODY)+".oledapack")));
            assertEquals(BODY.length,Files.size(temp.resolve(sha(BODY)+".part")));   // 整包已在盘上:不发布,但留给下一次
            // 下一次不重新下载:校验盘上的整包,通过就发布。
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            assertArrayEquals(BODY,Files.readAllBytes(cache(source).ensure(()->true,events::add)));
            assertEquals(1,server.endpoints.get("/cancel").downloads.get());
            assertEquals(0,server.endpoints.get("/cancel").resumes.get());
            assertNoPartFiles();
        }
    }
    @Test void aCancelledTransferKeepsItsBytesAndTheNextOneResumesFromThem() throws Exception {
        try(var server=new Server()) {
            var source=server.source("/resume",BODY,0,200);var active=new AtomicBoolean(true);
            assertThrows(IOException.class,()->cache(source).ensure(active::get,p->{
                if(p.stage()==ResourceDownloadCache.Stage.DOWNLOADING&&p.completed()>0)active.set(false);
            }));
            assertFalse(Files.exists(temp.resolve(sha(BODY)+".oledapack")));
            Path partial=temp.resolve(sha(BODY)+".part");
            long kept=Files.size(partial);
            assertTrue(kept>0&&kept<BODY.length);
            assertArrayEquals(Arrays.copyOf(BODY,(int)kept),Files.readAllBytes(partial));   // 留下的是正文的前缀
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            assertArrayEquals(BODY,Files.readAllBytes(cache(source).ensure(()->true,events::add)));
            var endpoint=server.endpoints.get("/resume");
            assertEquals(1,endpoint.resumes.get());assertEquals(kept,endpoint.resumedFrom.get());
            assertTrue(events.stream().anyMatch(p->p.stage()==ResourceDownloadCache.Stage.DOWNLOADING&&p.completed()==kept));
            assertNoPartFiles();
        }
    }
    @Test void aCancelledVolumeDownloadResumesInsideTheSecondVolume() throws Exception {
        byte[] first=Arrays.copyOfRange(BODY,0,45000), second=Arrays.copyOfRange(BODY,45000,BODY.length);
        try(var server=new Server()) {
            var a=server.source("/a",first,0,200);
            var b=server.source("/b",second,0,200);
            var split=new ResourceDownloadCache.Source("Gitee volumes",a.url(),List.of(
                    new ResourceDownloadCache.Part("public.oledapack.001",a.url(),first.length,sha(first)),
                    new ResourceDownloadCache.Part("public.oledapack.002",b.url(),second.length,sha(second))));
            var active=new AtomicBoolean(true);
            assertThrows(IOException.class,()->cache(split).ensure(active::get,p->{
                if(p.stage()==ResourceDownloadCache.Stage.DOWNLOADING&&p.completed()>first.length)active.set(false);
            }));
            Path partial=temp.resolve(sha(BODY)+".part");
            long kept=Files.size(partial);
            assertTrue(kept>first.length&&kept<BODY.length);
            assertArrayEquals(Arrays.copyOf(BODY,(int)kept),Files.readAllBytes(partial));
            assertArrayEquals(BODY,Files.readAllBytes(cache(split).ensure(()->true,p->{})));
            var endpoint=server.endpoints.get("/b");
            assertEquals(1,endpoint.resumes.get());assertEquals(kept-first.length,endpoint.resumedFrom.get());
            assertEquals(1,server.endpoints.get("/a").downloads.get());   // 第一卷已经下完:不重下
            assertNoPartFiles();
        }
    }
    @Test void aSourceThatIgnoresRangeRestartsFromZeroAndStillVerifiesTheWholePack() throws Exception {
        try(var server=new Server()) {
            var source=server.source("/whole-only",BODY,0,200);server.endpoints.get("/whole-only").ignoresRange=true;
            Files.write(temp.resolve(sha(BODY)+".part"),Arrays.copyOf(BODY,40_000));
            assertArrayEquals(BODY,Files.readAllBytes(cache(source).ensure(()->true,p->{})));
            assertEquals(2,server.endpoints.get("/whole-only").downloads.get());   // 一次续传请求被回成整包,然后从头下
            assertNoPartFiles();
        }
    }
    @Test void aCorruptFinishedPartialIsDiscardedAndDownloadedAgain() throws Exception {
        byte[] bad=BODY.clone();bad[7]^=1;
        try(var server=new Server()) {
            var source=server.source("/again",BODY,0,200);
            Files.write(temp.resolve(sha(BODY)+".part"),bad);
            assertThrows(IOException.class,()->cache(source).ensure(()->true,p->{}));
            assertNoPartFiles();
            assertArrayEquals(BODY,Files.readAllBytes(cache(source).ensure(()->true,p->{})));
            assertEquals(1,server.endpoints.get("/again").downloads.get());
        }
    }
    @Test void aTamperedPrefixIsRejectedByTheWholeFileDigestAndTheNextSourceStartsOver() throws Exception {
        try(var server=new Server()) {
            var tampered=server.source("/resumed",BODY,0,200);
            var clean=server.source("/clean",BODY,250,200);
            byte[] prefix=Arrays.copyOf(BODY,32*1024);prefix[10]^=1;
            Files.write(temp.resolve(sha(BODY)+".part"),prefix);
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            assertArrayEquals(BODY,Files.readAllBytes(cache(tampered,clean).ensure(()->true,events::add)));
            assertEquals(1,server.endpoints.get("/resumed").resumes.get());
            assertEquals(0,server.endpoints.get("/clean").resumes.get());
            assertTrue(events.stream().anyMatch(p->p.source().equals("/clean")
                    &&p.stage()==ResourceDownloadCache.Stage.DOWNLOADING&&p.completed()==0));
            assertNoPartFiles();
        }
    }
    @Test void unsuccessfulOrOversizedSourcesPreservePreviousCache() throws Exception {
        Files.createDirectories(temp);
        Path old=temp.resolve("old.oledapack");Files.writeString(old,"previous usable resources");
        try(var server=new Server()) {
            var missing=server.source("/missing",BODY,0,404);
            var oversized=server.source("/large",new byte[BODY.length+1],0,200);
            assertThrows(IOException.class,()->cache(missing,oversized).ensure(()->true,p->{}));
            assertEquals("previous usable resources",Files.readString(old));
            assertFalse(Files.exists(temp.resolve(sha(BODY)+".oledapack")));assertNoPartFiles();
        }
    }
    @Test void stalledProbeTimesOutAndDoesNotDelayReachableMirror() throws Exception {
        try(var server=new Server()) {
            var stalled=server.source("/stall",BODY,2_000,200);
            var reachable=server.source("/reachable",BODY,10,200);
            long start=System.nanoTime();
            assertArrayEquals(BODY,Files.readAllBytes(cache(stalled,reachable).ensure(()->true,p->{})));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1_500);
            assertEquals(0,server.endpoints.get("/stall").downloads.get());
        }
    }
    @Test void unsafeRedirectIsRejectedBeforeContactingRedirectDestination() throws Exception {
        try(var server=new Server()) {
            var target=server.source("/target",BODY,0,200);
            server.http.createContext("/redirect",exchange->{
                exchange.getResponseHeaders().set("Location",server.uri("/target").toString());
                exchange.sendResponseHeaders(302,-1);exchange.close();
            });
            var redirected=new ResourceDownloadCache.Source("redirect",server.uri("/redirect"));
            var manifest=new ResourceDownloadCache.Manifest(14,BODY.length,sha(BODY),List.of(redirected));
            var cache=new ResourceDownloadCache(temp,manifest,uri->uri.equals(redirected.url()),800,5_000);
            assertThrows(IOException.class,()->cache.ensure(()->true,p->{}));
            assertEquals(0,server.endpoints.get("/target").probes.get());
            assertEquals(0,server.endpoints.get("/target").downloads.get());
        }
    }
    @Test void productionConstructorRejectsInsecureAndLocalCandidateUris() throws Exception {
        for(String address:List.of("http://example.com/file","https://user:secret@example.com/file","https://example.com/file#fragment",
                "https://127.0.0.1/file","https://localhost/file","https://192.168.1.2/file","file:///tmp/resource")) {
            var manifest=new ResourceDownloadCache.Manifest(14,BODY.length,sha(BODY),List.of(new ResourceDownloadCache.Source("source",URI.create(address))));
            assertThrows(IllegalArgumentException.class,()->new ResourceDownloadCache(temp,manifest),address);
        }
    }
    private static byte[] delta(byte[] base,byte[] target) throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();
        try(var out=new java.io.DataOutputStream(bytes)) {
            out.write(new byte[]{'O','D','L','T','A','1',0,0});
            out.writeLong(base.length);out.writeLong(target.length);
            out.write(HexFormat.of().parseHex(sha(base)));out.write(HexFormat.of().parseHex(sha(target)));
            int shared=target.length/2;
            assertArrayEquals(Arrays.copyOf(base,shared),Arrays.copyOf(target,shared));
            out.writeInt(2);
            out.writeByte(0);out.writeLong(0);out.writeInt(shared);
            out.writeByte(1);out.writeInt(target.length-shared);out.write(target,shared,target.length-shared);
        }
        return bytes.toByteArray();
    }

    private ResourceDownloadCache deltaCache(byte[] base,byte[] target,byte[] patch,
            ResourceDownloadCache.Source full,ResourceDownloadCache.Source delta) throws Exception {
        var metadata=new ResourceDownloadCache.Delta(sha(base),base.length,sha(target),target.length,
                sha(patch),patch.length,"oleda-copy-add-v1",List.of(delta));
        return new ResourceDownloadCache(temp,new ResourceDownloadCache.Manifest(15,target.length,sha(target),
                List.of(full),metadata),uri->"http".equals(uri.getScheme())&&"127.0.0.1".equals(uri.getHost()),800,5_000);
    }

    private static byte[] nextBody() {
        byte[] target=BODY.clone();target[target.length-5]^=7;return target;
    }

    @Test void verifiedCiphertextDeltaRebuildsExactTargetAndRetainsTheBase() throws Exception {
        byte[] target=nextBody(),patch=delta(BODY,target);
        Path base=Files.write(temp.resolve(sha(BODY)+".oledapack"),BODY);
        try(var server=new Server()) {
            var full=server.source("/full",target,0,200);
            var small=server.source("/delta",patch,0,200);
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            Path rebuilt=deltaCache(BODY,target,patch,full,small).ensure(()->true,events::add);
            assertArrayEquals(target,Files.readAllBytes(rebuilt));assertArrayEquals(BODY,Files.readAllBytes(base));
            assertEquals(0,server.endpoints.get("/full").probes.get());
            assertEquals(0,server.endpoints.get("/full").downloads.get());
            assertEquals(1,server.endpoints.get("/delta").downloads.get());
            assertTrue(events.stream().anyMatch(p->p.stage()==ResourceDownloadCache.Stage.MERGING
                    &&p.total()==target.length&&p.completed()==target.length));
            assertEquals(ResourceDownloadCache.Stage.READY,events.getLast().stage());assertNoPartFiles();
        }
    }

    @Test void missingOrHashMismatchedBaseSkipsDeltaWithoutChangingTheOldFile() throws Exception {
        byte[] target=nextBody(),patch=delta(BODY,target),bad=BODY.clone();bad[0]^=1;
        Path base=temp.resolve(sha(BODY)+".oledapack");
        try(var server=new Server()) {
            var full=server.source("/full",target,0,200);
            var small=server.source("/delta",patch,0,200);
            for(boolean present:List.of(false,true)) {
                if(present)Files.write(base,bad);
                var cache=deltaCache(BODY,target,patch,full,small);
                Path installed=cache.ensure(()->true,p->{});
                assertArrayEquals(target,Files.readAllBytes(installed));Files.delete(installed);
                if(present)assertArrayEquals(bad,Files.readAllBytes(base));
            }
            assertEquals(0,server.endpoints.get("/delta").probes.get());
            assertEquals(0,server.endpoints.get("/delta").downloads.get());
            assertEquals(2,server.endpoints.get("/full").downloads.get());assertNoPartFiles();
        }
    }

    @Test void anExpiredDeltaBudgetStillAllowsOneHealthyFullDownload() throws Exception {
        byte[] target=nextBody(),patch=delta(BODY,target);
        Files.write(temp.resolve(sha(BODY)+".oledapack"),BODY);
        try(var server=new Server()) {
            var full=server.source("/full",target,0,200);
            var small=server.source("/delta",patch,0,200);
            var metadata=new ResourceDownloadCache.Delta(sha(BODY),BODY.length,sha(target),target.length,
                    sha(patch),patch.length,"oleda-copy-add-v1",List.of(small));
            var manifest=new ResourceDownloadCache.Manifest(15,target.length,sha(target),List.of(full),metadata);
            var cache=new ResourceDownloadCache(temp,manifest,
                    uri->"http".equals(uri.getScheme())&&"127.0.0.1".equals(uri.getHost()),800,500);
            var delayed=new AtomicBoolean();
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            Path result=cache.ensure(()->true,p->{
                events.add(p);
                if(p.stage()==ResourceDownloadCache.Stage.DOWNLOADING&&p.source().equals("/delta")
                        &&p.completed()>0&&delayed.compareAndSet(false,true)) {
                    try { Thread.sleep(650); }
                    catch(InterruptedException e) { Thread.currentThread().interrupt();throw new AssertionError(e); }
                }
            });
            assertTrue(delayed.get());
            assertArrayEquals(target,Files.readAllBytes(result));
            assertEquals(1,server.endpoints.get("/delta").downloads.get());
            assertEquals(1,server.endpoints.get("/full").downloads.get());
            assertFalse(events.stream().anyMatch(p->p.stage()==ResourceDownloadCache.Stage.FAILED));
            // 超时的那一截补丁留着下次续传;这里清掉,再确认没有别的残留。
            Files.deleteIfExists(temp.resolve(sha(patch)+".part"));assertNoPartFiles();
        }
    }

    @Test void damagedDeltaFallsBackToFullExactlyOnceWithinTheSameEnsure() throws Exception {
        byte[] target=nextBody(),patch=delta(BODY,target),bad=patch.clone();bad[bad.length-1]^=1;
        Files.write(temp.resolve(sha(BODY)+".oledapack"),BODY);
        try(var server=new Server()) {
            var full=server.source("/full",target,0,200);
            var small=server.source("/delta",patch,0,200);
            server.endpoints.get("/delta").downloadBody=bad;
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            assertArrayEquals(target,Files.readAllBytes(deltaCache(BODY,target,patch,full,small).ensure(()->true,events::add)));
            assertEquals(1,server.endpoints.get("/delta").downloads.get());
            assertEquals(1,server.endpoints.get("/full").downloads.get());
            assertFalse(events.stream().anyMatch(p->p.stage()==ResourceDownloadCache.Stage.FAILED));assertNoPartFiles();
        }
    }

    @Test void malformedDeltaAndCorruptFullTerminateWithoutPublishingOrLooping() throws Exception {
        byte[] target=nextBody(),patch=delta(BODY,target),badFull=target.clone();badFull[0]^=1;
        patch[patch.length-1]^=1; // Signed patch hash is valid, but its reconstructed target is not.
        Path base=Files.write(temp.resolve(sha(BODY)+".oledapack"),BODY);
        try(var server=new Server()) {
            var full=server.source("/full",target,0,200);
            var small=server.source("/delta",patch,0,200);
            server.endpoints.get("/full").downloadBody=badFull;
            var events=new ArrayList<ResourceDownloadCache.Progress>();
            assertThrows(IOException.class,()->deltaCache(BODY,target,patch,full,small).ensure(()->true,events::add));
            assertEquals(1,server.endpoints.get("/delta").downloads.get());
            assertEquals(1,server.endpoints.get("/full").downloads.get());
            assertEquals(ResourceDownloadCache.Stage.FAILED,events.getLast().stage());
            assertEquals(1,events.stream().filter(p->p.stage()==ResourceDownloadCache.Stage.FAILED).count());
            assertFalse(Files.exists(temp.resolve(sha(target)+".oledapack")));
            assertArrayEquals(BODY,Files.readAllBytes(base));assertNoPartFiles();
        }
    }

    @Test void cancellationDuringDeltaTransferOrRebuildNeverStartsAFullFallback() throws Exception {
        byte[] target=nextBody(),patch=delta(BODY,target);
        Files.write(temp.resolve(sha(BODY)+".oledapack"),BODY);
        try(var server=new Server()) {
            var full=server.source("/full",target,0,200);
            var small=server.source("/delta",patch,0,200);
            for(var stage:List.of(ResourceDownloadCache.Stage.DOWNLOADING,ResourceDownloadCache.Stage.MERGING)) {
                var active=new AtomicBoolean(true);
                var events=new ArrayList<ResourceDownloadCache.Progress>();
                assertThrows(java.io.InterruptedIOException.class,()->deltaCache(BODY,target,patch,full,small).ensure(active::get,p->{
                    events.add(p);if(p.stage()==stage&&p.completed()>0)active.set(false);
                }));
                assertEquals(0,server.endpoints.get("/full").probes.get());
                assertEquals(0,server.endpoints.get("/full").downloads.get());
                assertFalse(events.stream().anyMatch(p->p.stage()==ResourceDownloadCache.Stage.FAILED));
                assertFalse(Files.exists(temp.resolve(sha(target)+".oledapack")));
                // 补丁下到一半被取消:那一截留着续传。清掉,再确认没有别的残留。
                Files.deleteIfExists(temp.resolve(sha(patch)+".part"));assertNoPartFiles();
            }
        }
    }

    @Test void pruneKeepsTheCurrentAndDeltaBasePacksAndRemovesOlderPacksAndStaleTempFiles() throws Exception {
        Path current=temp.resolve(sha(BODY)+".oledapack"),older=temp.resolve(sha(new byte[]{1})+".oledapack");
        byte[] baseBytes=new byte[64*1024];new Random(5).nextBytes(baseBytes);
        String baseSha=sha(baseBytes);Path base=temp.resolve(baseSha+".oledapack");
        Files.write(current,BODY);Files.write(older,new byte[]{1});Files.write(base,baseBytes);
        Path stalePart=Files.createTempFile(temp,"stale-",".part"),freshPart=Files.createTempFile(temp,"fresh-",".part");
        Files.setLastModifiedTime(stalePart,java.nio.file.attribute.FileTime.from(java.time.Instant.now().minus(3,java.time.temporal.ChronoUnit.DAYS)));
        Path lock=Files.write(temp.resolve(sha(BODY)+".lock"),new byte[0]),notes=Files.write(temp.resolve("notes.txt"),new byte[]{9});
        var full=List.of(new ResourceDownloadCache.Source("full",URI.create("https://example.com/full")));
        var delta=new ResourceDownloadCache.Delta(baseSha,baseBytes.length,sha(BODY),BODY.length,sha(new byte[]{2}),1,
                ResourceDownloadCache.DELTA_CODEC,List.of(new ResourceDownloadCache.Source("patch",URI.create("https://example.com/patch"))));
        ResourceDownloadCache.prune(temp,new ResourceDownloadCache.Manifest(14,BODY.length,sha(BODY),full,delta));
        assertTrue(Files.exists(current));assertTrue(Files.exists(base));       // the second newest pack is the delta base
        assertFalse(Files.exists(older));assertFalse(Files.exists(stalePart)); // older packs and day-old temp files go
        assertTrue(Files.exists(freshPart));assertTrue(Files.exists(lock));assertTrue(Files.exists(notes));
        ResourceDownloadCache.prune(temp,new ResourceDownloadCache.Manifest(14,BODY.length,sha(BODY),full));
        assertFalse(Files.exists(base));                                       // once it is no longer a base it is just an old pack
        assertTrue(Files.exists(current));
    }

    private void assertNoPartFiles() throws IOException {
        try(var files=Files.list(temp)) { assertTrue(files.noneMatch(p->p.toString().endsWith(".part"))); }
    }
}
