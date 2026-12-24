package cn.oleda.find.resources;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** Fixed signed public resources, shared by content hash across game versions. No server fallback. */
public final class ResourceDownloadCache {
    /**
     * 选源探测的样本上限和时间窗(2026-12-13 用户实测「测速错误」)。以前每个来源只取 32 KB,谁先传完谁赢:
     * 那比的是建连和首字节,不是吞吐 —— 当天从本机实测,gh-proxy.org 首字节最早却只有约 0.2 MB/s,
     * GitHub 直连约 4 MB/s,160 MB 的包能差出十几分钟。现在每个来源最多取 1 MB、最多等 1.2 秒,
     * 按「首字节时间 + 按测得速度传完整包的时间」排名,逐个来源的结果都写进日志。
     */
    static final int PROBE_BYTES=1024*1024;
    static final long PROBE_WINDOW_MILLIS=1_200L;
    /** 第一个来源测完之后,其余来源最多再等这么久;还没回话的排在最后,仍然作为后备依次尝试。 */
    static final long PROBE_SELECT_MILLIS=2_000L;
    public static final long MAX_BYTES=256L*1024*1024;
    public enum Stage { CACHE_CHECK, WAITING, PROBING, DOWNLOADING, MERGING, VERIFYING, APPLYING, READY, FAILED }
    /** Bytes arrived in full and are not what the manifest promises: downloading again
     *  cannot help until a matching package is published. */
    public static final class CorruptResourceException extends IOException {
        public CorruptResourceException(String message){super(message);}
    }
    public enum Unit { BYTES, ITEMS, UNKNOWN }
    public record Progress(Stage stage,String source,long completed,long total,long bytesPerSecond,
                           Unit unit,String task) {
        public Progress(Stage stage,String source,long completed,long total,long bytesPerSecond) {
            this(stage,source,completed,total,bytesPerSecond,Unit.BYTES,"");
        }
    }
    public record Part(String file,URI url,long bytes,String sha256) {
        public Part {
            if(!file.matches("[A-Za-z0-9_-]{1,80}\\.oledapack\\.[0-9]{3}")||bytes<1||bytes>MAX_BYTES
                    ||!sha256.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid resource volume");
            Objects.requireNonNull(url);
        }
    }
    public record Source(String name,URI url,List<Part> parts) {
        public Source(String name,URI url){this(name,url,List.of());}
        public Source {
            Objects.requireNonNull(name);Objects.requireNonNull(url);
            parts=List.copyOf(parts);
            if(name.isBlank()||name.length()>64||name.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Invalid resource source name");
            if(!parts.isEmpty()&&(parts.size()<2||parts.size()>16||!url.equals(parts.getFirst().url())
                    ||parts.stream().map(Part::file).distinct().count()!=parts.size()
                    ||parts.stream().map(Part::url).distinct().count()!=parts.size()))
                throw new IllegalArgumentException("Invalid resource volume list");
        }
    }
    public static final String DELTA_CODEC="oleda-copy-add-v1";
    public record Delta(String baseSha256,long baseBytes,String targetSha256,long targetBytes,
                        String patchSha256,long patchBytes,String codec,List<Source> sources) {
        public Delta {
            sources=List.copyOf(sources);
            if(baseSha256==null||!baseSha256.matches("[a-f0-9]{64}")
                    ||targetSha256==null||!targetSha256.matches("[a-f0-9]{64}")
                    ||patchSha256==null||!patchSha256.matches("[a-f0-9]{64}")
                    ||baseBytes<1||baseBytes>MAX_BYTES||targetBytes<33||targetBytes>MAX_BYTES
                    ||patchBytes<1||patchBytes>=targetBytes||!DELTA_CODEC.equals(codec)
                    ||sources.isEmpty()||sources.size()>6
                    ||sources.stream().anyMatch(source->!source.parts().isEmpty())
                    ||sources.stream().map(Source::url).distinct().count()!=sources.size())
                throw new IllegalArgumentException("Invalid resource delta");
        }
    }
    public record Manifest(int version,long bytes,String sha256,List<Source> sources,Delta delta) {
        public Manifest(int version,long bytes,String sha256,List<Source> sources){this(version,bytes,sha256,sources,null);}
        public Manifest {
            Objects.requireNonNull(sha256);sources=List.copyOf(sources);
            if(version<1||bytes<33||bytes>MAX_BYTES||!sha256.matches("[a-f0-9]{64}")||sources.isEmpty()||sources.size()>6)
                throw new IllegalArgumentException("Invalid resource distribution");
            if(sources.stream().map(Source::url).distinct().count()!=sources.size())
                throw new IllegalArgumentException("Duplicate resource source");
            for(Source source:sources)if(!source.parts().isEmpty()&&source.parts().stream().mapToLong(Part::bytes).sum()!=bytes)
                throw new IllegalArgumentException("Resource volume lengths do not match release");
            if(delta!=null&&(!sha256.equals(delta.targetSha256())||bytes!=delta.targetBytes()))
                throw new IllegalArgumentException("Resource delta target does not match release");
        }
    }
    /** One timed sample per source. Failures carry their reason and rank last; every result is logged. */
    record Sample(Source source,long unitBytes,long bytesPerSecond,long responseMillis,long taken,long takenMillis,
                  IOException failure) {
        /** 首字节时间 + 按测得速度传完整个文件的时间:谁小谁先下完。 */
        long projectedNanos() {
            if(failure!=null||bytesPerSecond<=0)return Long.MAX_VALUE;
            return TimeUnit.MILLISECONDS.toNanos(responseMillis)+unitBytes*1_000_000_000L/bytesPerSecond;
        }
    }
    private final Path directory,target;
    private final Manifest manifest;
    private final Predicate<URI> allowed;
    private final int socketTimeoutMillis,totalTimeoutMillis;

    public ResourceDownloadCache(Path directory,Manifest manifest) {
        this(directory,manifest,ResourceDownloadCache::isProductionUri,5_000,240_000);
    }
    /** Local HTTP and short deadlines are an explicit package-local test seam. */
    ResourceDownloadCache(Path directory,Manifest manifest,Predicate<URI> allowed,int socketTimeoutMillis,int totalTimeoutMillis) {
        this.directory=Objects.requireNonNull(directory);this.manifest=Objects.requireNonNull(manifest);
        this.allowed=Objects.requireNonNull(allowed);this.socketTimeoutMillis=socketTimeoutMillis;this.totalTimeoutMillis=totalTimeoutMillis;
        if(socketTimeoutMillis<1||totalTimeoutMillis<1)throw new IllegalArgumentException("Invalid resource deadline");
        validateSources(manifest.sources());
        if(manifest.delta()!=null)validateSources(manifest.delta().sources());
        target=directory.resolve(manifest.sha256()+".oledapack");
    }

    private void validateSources(List<Source> sources) {
        for(Source source:sources){
            if(!safeUri(source.url())||!allowed.test(source.url()))
                throw new IllegalArgumentException("Invalid resource source URL");
            for(Part part:source.parts())if(!safeUri(part.url())||!allowed.test(part.url()))
                throw new IllegalArgumentException("Invalid resource volume URL");
        }
    }

    /** Valid cached content starts no connections, probes, or DNS requests. */
    public Path ensure(BooleanSupplier active,Consumer<Progress> progress)throws IOException {
        Objects.requireNonNull(active);Objects.requireNonNull(progress);
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(totalTimeoutMillis);
        try {
            emit(progress,Stage.CACHE_CHECK,"",0,0);check(active,deadline);
            if(validFile(active,deadline,progress))return ready(active,progress,deadline,"local-cache");
            Files.createDirectories(directory);
            try(var channel=FileChannel.open(directory.resolve(manifest.sha256()+".lock"),
                    StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
                FileLock lock=null;
                while(lock==null) {
                    check(active,deadline);
                    try {lock=channel.tryLock();}catch(OverlappingFileLockException ignored) {}
                    if(lock==null) {
                        emit(progress,Stage.WAITING,"",0,0);
                        try {Thread.sleep(40);}catch(InterruptedException e){Thread.currentThread().interrupt();throw cancelled();}
                    }
                }
                try(var held=lock) {
                    if(validFile(active,deadline,progress))return ready(active,progress,deadline,"local-cache");
                    // Each active ensure has one delta phase and one full phase. Never recurse on failure.
                    long phaseDeadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(totalTimeoutMillis);
                    String source=tryDelta(active,progress,phaseDeadline);
                    if(source==null){
                        checkActive(active);
                        // A slow optional patch cannot consume the complete download's one bounded attempt.
                        phaseDeadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(totalTimeoutMillis);
                        source=fetch(manifest.sources(),manifest.bytes(),manifest.sha256(),target,
                                active,progress,phaseDeadline);
                    }
                    return ready(active,progress,phaseDeadline,source);
                }
            }
        }catch(IOException failure) {
            if(active.getAsBoolean()&&!Thread.currentThread().isInterrupted())emit(progress,Stage.FAILED,"",0,0);
            throw failure;
        }
    }
    private boolean validFile(BooleanSupplier active,long deadline,Consumer<Progress> progress)throws IOException {
        return validFile(target,manifest.bytes(),manifest.sha256(),active,deadline,bytes->
                emit(progress,Stage.CACHE_CHECK,"local-cache",bytes,0));
    }
    private static boolean validFile(Path file,long expected,String sha,BooleanSupplier active,long deadline,
                                     LongConsumer progress)throws IOException {
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))return false;
        MessageDigest digest=digest();
        try(var input=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
            if(Files.size(file)!=expected)return false;
            byte[] buffer=new byte[32*1024];long bytes=0;int count;
            while((count=input.read(buffer))!=-1) {
                check(active,deadline);bytes+=count;
                if(bytes>expected)return false;
                digest.update(buffer,0,count);progress.accept(bytes);
            }
            check(active,deadline);
            return bytes==expected&&HexFormat.of().formatHex(digest.digest()).equals(sha);
        }catch(NoSuchFileException ignored) {return false;}
    }
    private String tryDelta(BooleanSupplier active,Consumer<Progress> progress,long deadline)throws IOException {
        Delta delta=manifest.delta();
        if(delta==null)return null;
        Path patch=null,rebuilt=null;
        try {
            Path base=directory.resolve(delta.baseSha256()+".oledapack");
            if(!validFile(base,delta.baseBytes(),delta.baseSha256(),active,deadline,bytes->
                    progress.accept(new Progress(Stage.CACHE_CHECK,"local-base",bytes,delta.baseBytes(),0,
                            Unit.BYTES,"校验增量基准资源包"))))return null;
            patch=Files.createTempFile(directory,delta.patchSha256()+"-",".part");
            String source=fetch(delta.sources(),delta.patchBytes(),delta.patchSha256(),patch,active,progress,deadline);
            rebuilt=Files.createTempFile(directory,manifest.sha256()+"-delta-",".part");
            check(active,deadline);
            progress.accept(new Progress(Stage.MERGING,source,0,delta.targetBytes(),0,Unit.BYTES,"重建增量资源包"));
            BinaryDelta.apply(base,patch,rebuilt,delta.baseBytes(),delta.baseSha256(),delta.targetBytes(),
                    delta.targetSha256(),()->active.getAsBoolean()&&System.nanoTime()<deadline,bytes->
                            progress.accept(new Progress(Stage.MERGING,source,bytes,delta.targetBytes(),0,
                                    Unit.BYTES,"重建增量资源包")));
            check(active,deadline);
            progress.accept(new Progress(Stage.VERIFYING,source,delta.targetBytes(),delta.targetBytes(),0,
                    Unit.BYTES,"校验增量目标资源包"));
            try(var file=FileChannel.open(rebuilt,StandardOpenOption.WRITE)){file.force(true);}
            check(active,deadline);
            Files.move(rebuilt,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            return source;
        }catch(IOException failure) {
            checkActive(active);
            if(failure instanceof InterruptedIOException&&!(failure instanceof SocketTimeoutException)
                    &&System.nanoTime()<deadline)throw failure;
            // Bad or timed-out delta bytes leave the baseline untouched and advance once to the full phase.
            return null;
        }finally {
            if(rebuilt!=null)Files.deleteIfExists(rebuilt);
            if(patch!=null)Files.deleteIfExists(patch);
        }
    }
    private Path ready(BooleanSupplier active,Consumer<Progress> progress,long deadline,String source)throws IOException {
        check(active,deadline);emit(progress,Stage.READY,source,manifest.bytes(),0);check(active,deadline);
        prune();                                  // 目标包已就绪:顺手清一下旧包
        return target;
    }
    /** 上一次清理旧包的时刻;至多每小时清一次(包不多,没必要每次成功都扫目录)。 */
    private static volatile long nextPruneNanos;

    /**
     * 清掉旧包(2026-12-12)。资源准备好之后调用:目录里只留当前包和增量基准包 —— 新版本发布后,
     * 本地那张「次新」的包就是拼增量包的基准(见 {@link #tryDelta}),必须留着;比它更早的包已经没人用了。
     * 顺带删掉一天前留下的下载临时文件(正在下载的临时文件是新的,不会被动到);锁文件留着。
     * 删不掉(别的进程正开着)或出任何错都不影响资源本身,下次再清。
     */
    private void prune() {
        long now=System.nanoTime();
        if(now<nextPruneNanos)return;
        nextPruneNanos=now+TimeUnit.HOURS.toNanos(1);
        prune(directory,manifest);
    }

    static void prune(Path directory,Manifest manifest) {
        Delta delta=manifest.delta();
        String keep=manifest.sha256()+".oledapack",base=delta==null?null:delta.baseSha256()+".oledapack";
        long staleBefore=System.currentTimeMillis()-TimeUnit.HOURS.toMillis(24);
        try(var files=Files.newDirectoryStream(directory)) {
            for(Path file:files) {
                String name=file.getFileName().toString();
                if(name.equals(keep)||name.equals(base)||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))continue;
                boolean oldPack=name.matches("[a-f0-9]{64}\\.oledapack");
                boolean stalePart=name.endsWith(".part")&&Files.getLastModifiedTime(file).toMillis()<staleBefore;
                if(oldPack||stalePart) {
                    try {Files.deleteIfExists(file);}
                    catch(IOException|RuntimeException ignored) { /* 多半是别的进程开着:留着下次再说 */ }
                }
            }
        } catch(IOException|RuntimeException ignored) {
            // 清理是顺手做的事:失败就算了
        }
    }
    private String fetch(List<Source> sources,long expected,String sha,Path output,BooleanSupplier active,
                         Consumer<Progress> progress,long deadline)throws IOException {
        progress.accept(new Progress(Stage.PROBING,"",0,expected,0));
        var pool=Executors.newFixedThreadPool(sources.size(),r->{var t=new Thread(r,"Oleda-resource-probe");t.setDaemon(true);return t;});
        var completed=new ExecutorCompletionService<Sample>(pool);
        List<Future<Sample>> jobs=new ArrayList<>();
        List<Set<HttpURLConnection>> opened=new ArrayList<>();
        IOException failed=new IOException("Public resource sources unavailable or invalid");
        try {
            for(Source source:sources) {
                Set<HttpURLConnection> connections=ConcurrentHashMap.newKeySet();opened.add(connections);
                jobs.add(completed.submit(()->probe(source,expected,sha,active,connections,deadline)));
            }
            // 全部测完才排名;但第一个测完之后最多再等 PROBE_SELECT_MILLIS,一个慢来源不能拖住所有人。
            List<Sample> samples=new ArrayList<>();
            long firstArrived=0;
            while(samples.size()<jobs.size()) {
                Sample sample=null;
                long until=samples.isEmpty()?deadline:Math.min(deadline,firstArrived
                        +TimeUnit.MILLISECONDS.toNanos(PROBE_SELECT_MILLIS));
                while(sample==null) {
                    check(active,deadline);
                    long wait=TimeUnit.NANOSECONDS.toMillis(until-System.nanoTime());
                    if(wait<=0)break;
                    try {var next=completed.poll(Math.max(1L,wait),TimeUnit.MILLISECONDS);if(next!=null)sample=next.get();}
                    catch(InterruptedException e){Thread.currentThread().interrupt();throw cancelled();}
                    catch(ExecutionException error){throw new IOException("Resource probe failed",error.getCause());}
                }
                if(sample==null)break;
                if(samples.isEmpty())firstArrived=System.nanoTime();
                samples.add(sample);
            }
            for(var job:jobs)job.cancel(true);
            disconnect(opened);
            rank(samples);
            List<Sample> order=new ArrayList<>();
            for(Sample sample:samples) {
                if(sample.failure()!=null)continue;                 // 探测就不合格的来源不再试
                order.add(sample);
            }
            // 还没测完的来源:排在最后当后备,照清单顺序。
            for(Source source:sources) {
                var measured=samples.stream().anyMatch(sample->sample.source().equals(source));
                if(!measured)order.add(new Sample(source,expected,0,Long.MAX_VALUE,0,0,null));
            }
            if(order.size()>1)System.out.println("[Oleda][resources] 选源顺序: "+String.join(" → ",
                    order.stream().map(sample->sample.source().name()).toList()));
            for(Sample sample:samples)if(sample.failure()!=null){failed=sample.failure();break;}
            for(Sample sample:order) {
                check(active,deadline);
                try {download(sample.source(),expected,sha,output,active,progress,deadline);return sample.source().name();}
                catch(IOException failure) {
                    check(active,deadline);
                    if(failure instanceof InterruptedIOException&&!(failure instanceof SocketTimeoutException))throw failure;
                    if(failure instanceof CorruptResourceException)failed=failure;
                    System.out.println("[Oleda][resources] 来源 "+sample.source().name()+" 下载失败: "+failure.getMessage());
                    /* Try the next candidate, in measured order. */
                }
            }
            throw failed;
        }finally {
            pool.shutdownNow();
            // A losing socket can be blocked in read; never delay the selected transfer on its close.
            disconnect(opened);
        }
    }
    /** 谁先下完整个包谁在前;测不出来的排在最后,彼此保持清单顺序。 */
    static void rank(List<Sample> samples) {
        samples.sort(Comparator.comparingLong(Sample::projectedNanos));
    }
    /** A losing socket can be blocked in read; closing it runs on its own thread so nobody waits for it. */
    private static void disconnect(List<Set<HttpURLConnection>> opened) {
        for(var connections:opened)for(var connection:connections) {
            var closer=new Thread(connection::disconnect,"Oleda-resource-cancel");closer.setDaemon(true);closer.start();
        }
    }
    private Sample probe(Source source,long completeBytes,String completeSha,BooleanSupplier active,
                         Set<HttpURLConnection> connections,long deadline) {
        long started=System.nanoTime();
        Sample sample;
        try {
            Part first=source.parts().isEmpty()?null:source.parts().getFirst();
            long bytes=first==null?completeBytes:first.bytes();
            String sha=first==null?completeSha:first.sha256();
            int expected=(int)Math.min(PROBE_BYTES,bytes);
            HttpURLConnection connection=open(source.url(),active,connections,deadline,"bytes=0-"+(expected-1));
            long firstByte=0,lastByte=0;int count=0;
            try {
                int status=connection.getResponseCode();
                if(status!=200&&status!=206)throw new IOException("HTTP "+status);
                checkEncoding(connection);
                long length=connection.getContentLengthLong();
                if(status==206) {
                    String range="bytes 0-"+(expected-1)+"/"+bytes;
                    if(!range.equals(connection.getHeaderField("Content-Range"))||(length>=0&&length!=expected))
                        throw new IOException("Resource probe range mismatch");
                }else if(length>=0&&length!=bytes)throw new IOException("Resource probe length mismatch");
                try(var input=connection.getInputStream()) {
                    byte[] taken=new byte[expected];
                    long window=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(PROBE_WINDOW_MILLIS);
                    // 取满一个样本,或者时间窗到了就停:慢的来源不用等它把样本取满。
                    while(count<expected&&System.nanoTime()<window) {
                        check(active,deadline);
                        int read=input.read(taken,count,expected-count);
                        if(read<0)throw new IOException("Incomplete resource probe");
                        if(firstByte==0)firstByte=System.nanoTime();
                        lastByte=System.nanoTime();count+=read;
                    }
                    check(active,deadline);
                    if(count==expected&&expected==bytes
                            &&!HexFormat.of().formatHex(digest().digest(taken)).equals(sha))
                        throw new IOException("Resource probe hash mismatch");
                }
                // 首字节之后的吞吐。一次就读完的样本至少按 1 毫秒算,免得除出来是无穷大。
                long elapsed=Math.max(1_000_000L,lastByte-firstByte);
                sample=new Sample(source,bytes,count*1_000_000_000L/elapsed,
                        TimeUnit.NANOSECONDS.toMillis(firstByte-started),count,TimeUnit.NANOSECONDS.toMillis(elapsed),null);
            } finally { connection.disconnect();connections.remove(connection); }
        } catch(IOException failure) {
            sample=new Sample(source,0,0,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started),0,0,failure);
        } catch(RuntimeException error) {
            sample=new Sample(source,0,0,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started),0,0,new IOException(error));
        }
        System.out.println("[Oleda][resources] 选源测速 "+source.name()+": "+(sample.failure()==null
                ?(sample.bytesPerSecond()/1024)+" KB/s(取了 "+(sample.taken()/1024)+" KB,首字节 "+sample.responseMillis()+" ms)"
                :"失败, "+sample.failure().getMessage()));
        return sample;
    }
    /** Signals that the server did not honour the byte range, so the transfer starts over from zero. */
    private static final class Restart extends IOException { Restart(){super("Resource source cannot resume");} }
    /** Where a resumed unit starts in the partial file, and how much of it is already on disk. */
    private record Resumable(long skip,long unitStart) {}

    private void download(Source source,long expected,String sha,Path destination,BooleanSupplier active,
                          Consumer<Progress> progress,long deadline)throws IOException {
        long sourceDeadline=Math.min(deadline,System.nanoTime()+TimeUnit.SECONDS.toNanos(120));
        Set<HttpURLConnection> connections=ConcurrentHashMap.newKeySet();
        List<Part> parts=source.parts();
        // 断点续传(2026-12-13):没下完的字节留在固定名字的 <sha>.part 里,超时、断线、换来源、下次进服都从断点
        // 接着下。同一个哈希就是同一份内容,各来源、各分卷拼接后字节一致;收尾仍然整包验哈希,接错会被拒。
        Path partial=directory.resolve(sha+".part");
        // READ is for feed(): a resumed transfer re-reads the bytes that are already on disk.
        FileChannel channel=FileChannel.open(partial,StandardOpenOption.CREATE,StandardOpenOption.READ,
                StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        try {
            if(channel.size()>expected)channel.truncate(0);
            MessageDigest whole=digest();long start=System.nanoTime();
            for(int attempt=0;;attempt++) {
                long have=attempt==0?channel.size():0;
                check(active,sourceDeadline);
                progress.accept(new Progress(Stage.DOWNLOADING,source.name(),have,expected,0));
                if(have>0)System.out.println("[Oleda][resources] 续传 "+source.name()+": 已有 "+(have/1024)+" / "
                        +(expected/1024)+" KB");
                start=System.nanoTime();whole=digest();
                channel.position(have);
                if(have>0)feed(whole,channel,0,have);
                long offset=0;int first=0;
                while(first<parts.size()&&offset+parts.get(first).bytes()<=have){offset+=parts.get(first).bytes();first++;}
                try {
                    if(parts.isEmpty()) {
                        if(have<expected)transfer(source.url(),expected,sha,channel,whole,active,connections,sourceDeadline,
                                progress,source.name(),"",have,start,expected,have>0?new Resumable(have,0):null);
                    }else for(int i=first;i<parts.size();i++) {
                        Part part=parts.get(i);
                        long skip=Math.max(0,have-offset);
                        transfer(part.url(),part.bytes(),part.sha256(),channel,whole,active,connections,sourceDeadline,progress,
                                source.name(),"下载并合并分卷 "+(i+1)+"/"+parts.size(),offset+skip,start,expected,
                                skip>0?new Resumable(skip,offset):null);
                        offset+=part.bytes();
                    }
                    break;
                }catch(Restart ignored) {
                    // 服务端不认续传(回了整包,或者范围对不上):盘上的半截作废,从头下;只重来这一次。
                    if(attempt>0)throw ignored;
                    System.out.println("[Oleda][resources] 来源 "+source.name()+" 不支持续传,从头下载");
                }
            }
            progress.accept(new Progress(Stage.VERIFYING,source.name(),expected,expected,0));check(active,sourceDeadline);
            if(!HexFormat.of().formatHex(whole.digest()).equals(sha))
                throw new CorruptResourceException("Resource hash or length mismatch");
            channel.force(true);
            check(active,sourceDeadline);
            channel.close();
            // Same-directory atomic publication: incomplete data never becomes a cache hit.
            Files.move(partial,destination,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            long millis=Math.max(1L,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
            System.out.println("[Oleda][resources] 下载完成 "+source.name()+": "+(expected/1048576)+" MB, "+millis
                    +" ms, 平均 "+(expected*1000L/millis/1024)+" KB/s");
        }catch(CorruptResourceException corrupt) {
            // 整包或某一卷对不上:盘上的字节没有利用价值,不留给下一次。(Windows 上开着句柄删不掉,先关。)
            try {channel.close();}catch(IOException ignored) { /* closing twice is fine */ }
            Files.deleteIfExists(partial);throw corrupt;
        }finally {
            try {channel.close();}catch(IOException ignored) { /* already closed */ }
        }
    }
    private void transfer(URI uri,long expected,String sha,FileChannel partial,MessageDigest whole,BooleanSupplier active,
                          Set<HttpURLConnection> connections,long deadline,Consumer<Progress> progress,String source,
                          String task,long completed,long start,long total,Resumable resume)throws IOException{
        HttpURLConnection connection=open(uri,active,connections,deadline,resume==null?null:"bytes="+resume.skip()+"-");
        MessageDigest part=digest();
        try{
            int status=connection.getResponseCode();
            checkEncoding(connection);long length=connection.getContentLengthLong();
            long from=0;
            if(resume==null) {
                if(status!=200)throw new IOException("Resource download HTTP status "+status);
            }else if(status==206
                    &&("bytes "+resume.skip()+"-"+(expected-1)+"/"+expected).equals(connection.getHeaderField("Content-Range"))
                    &&(length<0||length==expected-resume.skip())) {
                feed(part,partial,resume.unitStart(),resume.unitStart()+resume.skip());
                from=resume.skip();
            }else throw new Restart();
            if(length>=0&&length!=expected-from)throw new IOException("Resource length mismatch");
            try(var input=connection.getInputStream()){
                copyVerified(input,Channels.newOutputStream(partial),expected-from,sha,whole,part,active,deadline,bytes->{
                    long done=completed+bytes;
                    long rate=(long)(done*1_000_000_000d/Math.max(1,System.nanoTime()-start));
                    progress.accept(new Progress(Stage.DOWNLOADING,source,done,total,rate,Unit.BYTES,task));
                });
            }
        }finally{connection.disconnect();connections.remove(connection);}
    }

    /**
     * SHA-256 的内部状态导不出来:续传时已经下载的那一段从盘上重读一遍喂进去。按位置读,不动写入位置。
     */
    private static void feed(MessageDigest digest,FileChannel partial,long from,long to)throws IOException {
        ByteBuffer window=ByteBuffer.allocate(256*1024);
        while(from<to) {
            window.clear();window.limit((int)Math.min(window.capacity(),to-from));
            while(window.hasRemaining()) {
                int count=partial.read(window,from);
                if(count<=0)throw new EOFException("Partial resource changed during resume");
                from+=count;
            }
            digest.update(window.array(),0,window.position());
        }
    }

    /** Reconstruct local volumes in their signed order. Caller verifies the complete pack before installation. */
    public static void assembleLocal(Path folder,Path output,List<Part> parts,BooleanSupplier active)throws IOException{
        assembleLocal(folder,output,parts,active,p->{});
    }

    public static void assembleLocal(Path folder,Path output,List<Part> parts,BooleanSupplier active,
                                     Consumer<Progress> progress)throws IOException{
        long deadline=System.nanoTime()+TimeUnit.MINUTES.toNanos(2);
        MessageDigest whole=digest();
        long total=parts.stream().mapToLong(Part::bytes).sum(), completed=0;
        try(var stream=Files.newOutputStream(output)){
            for(int i=0;i<parts.size();i++){
                Part part=parts.get(i);
                long base=completed;
                String task="合并并校验分卷 "+(i+1)+"/"+parts.size();
                progress.accept(new Progress(Stage.MERGING,"手动导入",base,total,0,Unit.BYTES,task));
                Path file=folder.resolve(part.file());
                if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)!=part.bytes())
                    throw new IOException("Missing or incomplete resource volume");
                try(var input=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){
                    copyVerified(input,stream,part.bytes(),part.sha256(),whole,digest(),active,deadline,
                            bytes->progress.accept(new Progress(Stage.MERGING,"手动导入",base+bytes,total,0,Unit.BYTES,task)));
                }
                completed+=part.bytes();
            }
        }
    }

    private static void copyVerified(InputStream input,OutputStream output,long expected,String sha,MessageDigest whole,
                                     MessageDigest part,BooleanSupplier active,long deadline,LongConsumer progress)throws IOException{
        byte[] buffer=new byte[32*1024];long bytes=0;int count;
        while((count=input.read(buffer))!=-1){
            check(active,deadline);
            if(bytes+count>expected)throw new CorruptResourceException("Oversized resource response");
            output.write(buffer,0,count);whole.update(buffer,0,count);part.update(buffer,0,count);bytes+=count;
            progress.accept(bytes);
        }
        if(bytes!=expected||!sha.equals(HexFormat.of().formatHex(part.digest())))
            throw new CorruptResourceException("Resource volume hash or length mismatch");
    }

    private HttpURLConnection open(URI uri,BooleanSupplier active,Set<HttpURLConnection> connections,long deadline,
                                   String range)throws IOException {
        for(int redirects=0;redirects<=4;redirects++) {
            check(active,deadline);
            if(!safeUri(uri)||!allowed.test(uri))throw new IOException("Unsafe resource redirect");
            var connection=PublicResourceConnection.open(uri);connections.add(connection);
            int timeout=(int)Math.max(1,Math.min(socketTimeoutMillis,TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime())));
            connection.setConnectTimeout(timeout);connection.setReadTimeout(timeout);connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent","Oleda-ResourceCache/1");connection.setRequestProperty("Accept-Encoding","identity");
            connection.setRequestProperty("Connection","close");
            if(range!=null)connection.setRequestProperty("Range",range);
            try {
                int status=connection.getResponseCode();
                if(status!=301&&status!=302&&status!=303&&status!=307&&status!=308)return connection;
                String location=connection.getHeaderField("Location");
                if(location==null)throw new IOException("Missing resource redirect");
                try {uri=uri.resolve(location);}catch(IllegalArgumentException invalid){throw new IOException("Invalid resource redirect");}
            }catch(IOException failure){connection.disconnect();connections.remove(connection);throw failure;}
            connection.disconnect();connections.remove(connection);
        }
        throw new IOException("Too many resource redirects");
    }
    private static void checkEncoding(HttpURLConnection connection)throws IOException {
        String encoding=connection.getHeaderField("Content-Encoding");
        if(encoding!=null&&!encoding.equalsIgnoreCase("identity"))throw new IOException("Unexpected resource content encoding");
    }
    private void emit(Consumer<Progress> listener,Stage stage,String source,long completed,long rate) {
        listener.accept(new Progress(stage,source,completed,manifest.bytes(),rate));
    }
    private static void check(BooleanSupplier active,long deadline)throws IOException {
        checkActive(active);
        if(System.nanoTime()>=deadline)throw new IOException("Resource operation timed out");
    }
    private static void checkActive(BooleanSupplier active)throws InterruptedIOException {
        if(!active.getAsBoolean()||Thread.currentThread().isInterrupted())throw cancelled();
    }
    private static InterruptedIOException cancelled(){return new InterruptedIOException("Resource operation cancelled");}
    private static MessageDigest digest(){try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new AssertionError(e);}}
    private static boolean safeUri(URI uri) {
        return uri.isAbsolute()&&!uri.isOpaque()&&uri.getHost()!=null&&!uri.getHost().isBlank()
                &&uri.getRawUserInfo()==null&&uri.getRawFragment()==null&&uri.toASCIIString().length()<=4096
                &&uri.getPort()!=0&&uri.getPort()<=65535;
    }
    static boolean isProductionUri(URI uri) {
        if(!safeUri(uri)||!"https".equalsIgnoreCase(uri.getScheme()))return false;
        String host=uri.getHost().toLowerCase(Locale.ROOT).replaceAll("\\.$","");
        if(host.equals("localhost")||host.endsWith(".localhost")||host.endsWith(".local")||!host.contains("."))return false;
        if(host.matches("[0-9.]+")) {
            try {var address=InetAddress.getByName(host);return !address.isAnyLocalAddress()&&!address.isLoopbackAddress()
                    &&!address.isLinkLocalAddress()&&!address.isSiteLocalAddress()&&!address.isMulticastAddress();}
            catch(UnknownHostException ignored){return false;}
        }
        // Public hostname sources (including GitHub redirect hosts) are supplied only by the signed manifest.
        return !host.contains(":");
    }
}
