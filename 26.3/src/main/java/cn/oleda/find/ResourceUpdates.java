package cn.oleda.find;

import com.google.gson.JsonObject;
import cn.oleda.find.resources.ResourceDistribution;
import cn.oleda.find.resources.ResourceDownloadCache;
import cn.oleda.find.resources.CombinedResourcePack;
import cn.oleda.find.secure.SecureSession;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;

/** Public resources installed from a signed release or the import folder. */
public final class ResourceUpdates {
    /** The public pack may arrive before the signed index key. */
    private static final class WaitingForIndexKey extends java.io.IOException {
        WaitingForIndexKey() { super("Waiting for matching index key"); }
    }
    private record Offer(Path config,int version,String hash,String resources,byte[] key,
                         ResourceDownloadCache.Manifest distribution,ResourceDistribution.Combined combined,
                         java.util.function.BooleanSupplier authorized) {}
    record Index(int version,String sha256,WorldgenData data) {}
    private static volatile Index index;
    /**
     * Live parse progress for the server-authoritative structure component.
     * The parsed index is installed asynchronously, so initialization must see
     * this work before {@link #index(int)} can become non-null.
     */
    private record IndexLoadState(int version, WorldgenData.LoadProgress progress) {}
    private static volatile IndexLoadState indexLoadState;
    private record PreparedIndex(Index index, String keyHash) {}
    private static PreparedIndex preparedIndex; // accessed under INSTALL
    private static volatile CombinedResourcePack.Verified verifiedPack;
    private static volatile ResourceDownloadCache.Progress startupProgress;
    private static Future<?> startupCheck;
    private static Offer awaitingIndexKey;
    private static final Object INSTALL = new Object();
    private static volatile Offer offer;
    private static volatile Offer pendingImported;
    private static volatile String status="有新资源可更新";
    private static volatile ResourceDownloadCache.Progress progress;
    private static final ResourceProgressPresentation PRESENTATION = new ResourceProgressPresentation();
    private static volatile Offer manualWork;
    private static Future<?> automatic;
    private static long nextAttempt;
    private static int attempts;
    /** Whole package arrived but does not match the manifest; this many in a row ends the automatic retry. */
    private static final int CORRUPT_RETRY_LIMIT = 4;
    private static int corruptAttempts;
    private static Offer scannedOffer;
    private static final Map<Path,String> seen=new HashMap<>();
    private static final ScheduledExecutorService WORK=Executors.newSingleThreadScheduledExecutor(task->{
        Thread t=new Thread(task,"Oleda-resource-import");t.setDaemon(true);return t;
    });
    private static final ExecutorService DOWNLOAD=Executors.newSingleThreadExecutor(task->{
        Thread t=new Thread(task,"Oleda-public-resources");t.setDaemon(true);return t;
    });
    static {WORK.scheduleWithFixedDelay(()->{poll();schedule();},1,1,TimeUnit.SECONDS);}
    private ResourceUpdates(){}

    /** Check the most recent installed pack before joining a world. Only encrypted bytes are read. */
    public static synchronized void warmUp(){
        // 2026-12-13 用户口径:进游戏时的资源校验可以关(设置 launchIntegrityCheck);2026-12-19 主人:
        // 「资源校验以后默认关闭除非设置内高级内打开开关」,默认改成关。关了就不再把约 200 MB 的已装
        // 资源重新算一遍校验值:资源包只读不算(trust),界面资源只查清单和大小。版本比对和升级不受
        // 影响;未校验的资源包装不上时,下一次尝试会退回完整校验。
        boolean integrity=launchIntegrityCheck();
        CloudUiAssets.warmUp(integrity);
        if(startupCheck==null) startupCheck=DOWNLOAD.submit(()->verifyStartupCache(integrity));
    }

    /** 启动时是否重新计算已装资源的校验值(设置项;配置还没读到时按默认,即关闭)。卡片门(ClientAccess)也要问它。 */
    public static boolean launchIntegrityCheck(){
        FindConfig config=cn.oleda.find.OledaFind.config();
        return config!=null&&config.launchIntegrityCheck;
    }

    public static ResourceDownloadCache.Progress startupProgress(){return startupProgress;}

    private static void verifyStartupCache(boolean integrity){
        Path directory=sharedCache();
        if(!Files.isDirectory(directory))return;
        try(var files=Files.list(directory)){
            Path latest=files.filter(file->file.getFileName().toString().matches("[a-f0-9]{64}\\.oledapack"))
                    .filter(file->Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))
                    .max(Comparator.comparing(ResourceUpdates::cacheModified)).orElse(null);
            if(latest==null)return;
            String sha=latest.getFileName().toString().substring(0,64);
            long bytes=Files.size(latest);
            verifiedPack=integrity?CombinedResourcePack.verify(latest,bytes,sha,()->true,done->
                    startupProgress=new ResourceDownloadCache.Progress(ResourceDownloadCache.Stage.CACHE_CHECK,
                            "local-cache",done,bytes,0,ResourceDownloadCache.Unit.BYTES,"启动时校验资源缓存"))
                    :CombinedResourcePack.trust(latest,bytes,sha,()->true);
            System.out.println(integrity?"[Oleda][resources] 启动缓存校验完成，"+bytes+" bytes"
                    :"[Oleda][resources] 启动缓存已读取，未重新校验（设置里关了进游戏时校验），"+bytes+" bytes");
        }catch(java.io.IOException failure){
            // Leave the local file in place. The signed release will decide whether a fresh download is needed.
            System.out.println("[Oleda][resources] 启动缓存校验未通过，将按签名清单重新获取");
        }finally{startupProgress=null;}
    }

    private static java.nio.file.attribute.FileTime cacheModified(Path file){
        try{return Files.getLastModifiedTime(file,LinkOption.NOFOLLOW_LINKS);}
        catch(java.io.IOException gone){return java.nio.file.attribute.FileTime.fromMillis(0);}
    }

    /** Called after the signed session installs a data key. Never apply a pack on the network thread. */
    public static void onIndexAuthorization(){
        WORK.execute(ResourceUpdates::schedule);
    }

    private static boolean hasIndexKey(Offer current){
        return SecureSession.hasSession() && SecureSession.dataKeyVersion()==current.combined().structureVersion();
    }

    public static boolean available(){
        Offer current=offer;
        return active(current)&&needed(current);
    }
    /** True only when the required public resource set needs a manual package or automatic work failed. */
    public static boolean manualImportNeeded(){
        Offer current=offer;
        var currentProgress=progress;
        return active(current)&&needed(current)&&(current.distribution()==null
                ||currentProgress!=null
                &&currentProgress.stage()==ResourceDownloadCache.Stage.FAILED);
    }
    private static boolean needed(Offer current){
        Index loaded=index;
        return !current.resources().equals(Waypoints.resourceHash())
                || current.combined()!=null&&(loaded==null||loaded.version()!=current.combined().structureVersion()
                || !loaded.sha256().equals(current.combined().structureSha256())
                || current.combined().uiAssetsSha256()!=null
                && !CloudUiAssets.installed(current.combined().uiAssetsSha256()));
    }
    static Index index(int keyVersion){
        Index loaded=index;
        if(loaded==null||loaded.version()!=keyVersion)return null;
        Offer current=offer;
        if(active(current)&&current.combined()!=null&&current.combined().structureVersion()==keyVersion
                &&!loaded.sha256().equals(current.combined().structureSha256()))return null;
        return loaded;
    }
    /** An authorized bundle is still being downloaded, verified or prepared for this index key. */
    public static boolean indexPreparationPending(int keyVersion) {
        Offer current=offer;
        if(keyVersion<=0||!active(current)||current.combined()==null
                ||current.combined().structureVersion()!=keyVersion||index(keyVersion)!=null
                ||current.distribution()==null)return false;
        var state=progress;
        return state==null||state.stage()!=ResourceDownloadCache.Stage.FAILED;
    }
    /** Fresh parse progress for the current authenticated structure revision. */
    public static WorldgenData.LoadProgress indexLoadProgress(int keyVersion) {
        IndexLoadState state = indexLoadState;
        return keyVersion > 0 && index == null && state != null && state.version() == keyVersion
                ? state.progress() : null;
    }
    public static String label(){return status;}
    /** Stable identity for the currently advertised server resource revision. */
    public static String presentationRevision(){
        Offer current=offer;
        return current==null?null:current.version()+"|"+current.hash()+"|"+current.resources();
    }
    /** Optional image updates never count toward required initialization readiness. */
    public static ResourceDownloadCache.Progress progress(){return progress;}
    public static ResourceDownloadCache.Progress hudProgress(){
        var current=progress;
        if (manualImportNeeded()) return current;
        return PRESENTATION.visible(System.nanoTime());
    }
    /**
     * True while the presentation still owes the user a reported resource step.
     * The work itself may already be installed ({@link #available()} is false
     * from that moment), but the queued steps and the READY hold must play out.
     */
    public static boolean presenting(){
        return !manualImportNeeded() && PRESENTATION.presenting(System.nanoTime());
    }
    public static void configureAuthorized(Path config, JsonObject document, byte[] key) {
        int connection = SecureSession.resourceConnection();
        configure(config, document, key,
                () -> connection == SecureSession.resourceConnection() && SecureSession.hasSession());
    }

    static synchronized void configure(Path config,JsonObject document,byte[] key,
                                       java.util.function.BooleanSupplier authorized){
        if (!authorized.getAsBoolean()) return;
        int version=document.get("version").getAsInt();
        String hash=document.get("packageSha256").getAsString(),resources=document.get("resourceHash").getAsString();
        if(!hash.matches("[a-f0-9]{64}")||!resources.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("resource digest");
        ResourceDownloadCache.Manifest distribution=null;
        ResourceDistribution.Combined combined=null;
        boolean invalidDistribution=false;
        try{distribution=ResourceDistribution.fromSigned(document).orElse(null);}
        catch(IllegalArgumentException invalid){invalidDistribution=true;}
        try{combined=ResourceDistribution.combinedFromSigned(document).orElse(null);}
        catch(IllegalArgumentException invalid){invalidDistribution=true;}
        byte[] combinedKey=null;
        if(combined!=null&&combined.waypointVersion()!=version){
            try{
                combinedKey=Base64.getUrlDecoder().decode(document.get("combinedWaypointKey").getAsString());
                if(combinedKey.length!=32)throw new IllegalArgumentException("Invalid snapshot key");
            }catch(RuntimeException invalid){
                if(combinedKey!=null)Arrays.fill(combinedKey,(byte)0);
                combinedKey=null;combined=null;invalidDistribution=true;
            }
        }
        if(combined!=null){
            version=combined.waypointVersion();hash=combined.waypointSha256();resources=combined.waypointResourceHash();
            distribution=combined.download();
        }
        byte[] selectedKey=combinedKey==null?key:combinedKey;
        Offer previous=offer;
        if(previous!=null&&previous.config().equals(config)&&previous.version()==version&&previous.hash().equals(hash)
                &&previous.resources().equals(resources)&&Objects.equals(previous.distribution(),distribution)
                &&Objects.equals(previous.combined(),combined)&&Arrays.equals(previous.key(),selectedKey)){
            if(combinedKey!=null)Arrays.fill(combinedKey,(byte)0);
            return;
        }
        if(automatic!=null){automatic.cancel(true);automatic=null;}
        Offer current=new Offer(config,version,hash,resources,selectedKey.clone(),distribution,combined,authorized);offer=current;pendingImported=null;
        if(combinedKey!=null)Arrays.fill(combinedKey,(byte)0);
        if(previous!=null)Arrays.fill(previous.key(),(byte)0);
        progress=null;PRESENTATION.reset();status=invalidDistribution?"资源源不可用，可手动导入":"有新资源可更新";
        // Give the import watcher first chance only when the matching local cache is missing.
        var saved=verifiedPack;
        nextAttempt=combined!=null&&(saved==null||!saved.matches(distribution.sha256()))
                &&Files.isDirectory(config.resolve("resource-import"))
                ?System.nanoTime()+TimeUnit.SECONDS.toNanos(3):0;
        awaitingIndexKey=null;attempts=0;corruptAttempts=0;schedule();
    }

    private static boolean active(Offer current) {
        return current != null && offer == current && current.authorized().getAsBoolean();
    }

    private static synchronized void schedule(){
        Offer current=offer;
        if(!active(current)||manualWork==current||current.distribution()==null||!needed(current)||System.nanoTime()<nextAttempt
                ||startupCheck!=null&&!startupCheck.isDone()
                ||automatic!=null&&!automatic.isDone()
                ||awaitingIndexKey==current&&!hasIndexKey(current)
                )return;
        automatic=DOWNLOAD.submit(()->download(current));
    }

    private static Path sharedCache(){
        String override=System.getProperty("oleda.resources.cache");
        return override==null?Path.of(System.getProperty("user.home"),".oleda","cache","resources-v1"):Path.of(override);
    }

    private static void download(Offer current){
        boolean waiting=false, successful=false, corrupt=false;
        CombinedResourcePack.Verified saved=null;
        try{
                        long flowStarted=System.currentTimeMillis();
            var combined=current.combined();
            var manifest=current.distribution();
            saved=verifiedPack;
            var pack=combined==null||saved==null?null:saved.authorizedPack(
                    manifest.bytes(),manifest.sha256(),current.hash(),combined.structureSha256(),
                    combined.uiAssetsSha256());
            boolean cached=pack!=null;
            Path file=null;
            String[] downloadSource={""};
            if(pack==null) file=new ResourceDownloadCache(sharedCache(),current.distribution()).ensure(()->active(current)&&manualWork!=current&&needed(current)
                    ,p->{
                synchronized(ResourceUpdates.class){
                    if(!active(current)||manualWork==current)return;
                    if(p.stage()==ResourceDownloadCache.Stage.READY)downloadSource[0]=p.source();
                    else {
                        progress=p;
                        PRESENTATION.offer(p,System.nanoTime());
                    }
                    status=switch(p.stage()){
                        case CACHE_CHECK->"正在校验资源缓存";
                        case WAITING->"等待另一客户端准备资源";
                        case PROBING->"正在选择资源来源";
                        case DOWNLOADING->String.format(Locale.ROOT,"资源更新 %.1f/%.1f MB",p.completed()/1048576d,p.total()/1048576d);
                        case MERGING->"正在合并资源分卷";
                        case VERIFYING->"正在校验资源包";
                        case APPLYING,READY->"正在应用资源包";
                        case FAILED->"资源下载失败，可手动导入";
                    };
                }
            });
            if(!active(current)||manualWork==current||!needed(current))return;
            if(pack==null)System.out.println("[Oleda][resources] 资源包已就位："+downloadSource[0]+"，"
                    +(System.currentTimeMillis()-flowStarted)+" ms");
            if(combined!=null&&pack==null){
                String source=downloadSource[0];
                cached="local-cache".equals(source);
                long verifyStarted=System.currentTimeMillis();
                var verified=CombinedResourcePack.verify(file,manifest.bytes(),manifest.sha256(),
                        current.hash(),combined.structureSha256(),combined.uiAssetsSha256(),
                        ()->active(current)&&manualWork!=current,done->report(current,false,
                                ResourceDownloadCache.Stage.VERIFYING,source,done,manifest.bytes(),
                                ResourceDownloadCache.Unit.BYTES,"校验资源包与组件"));
                pack=verified.authorizedPack(manifest.bytes(),manifest.sha256(),current.hash(),
                        combined.structureSha256(),combined.uiAssetsSha256());
                if(pack==null)throw new ResourceDownloadCache.CorruptResourceException("Signed resource component digest mismatch");
                System.out.println("[Oleda][resources] 资源包校验完成："+(System.currentTimeMillis()-verifyStarted)+" ms");
                synchronized(ResourceUpdates.class){
                    if(!active(current)||manualWork==current)return;
                    verifiedPack=verified;
                }
            }
            if(combined!=null&&!hasIndexKey(current))throw new WaitingForIndexKey();
            boolean picturesAlreadyInstalled=current.resources().equals(Waypoints.resourceHash());
            long installStarted=System.currentTimeMillis();
            boolean ok=install(current,file,false,pack);
            System.out.println("[Oleda][resources] 资源应用"+(ok?"完成":"未完成")+"："+(System.currentTimeMillis()-installStarted)
                    +" ms，从开始准备资源算起 "+(System.currentTimeMillis()-flowStarted)+" ms");
            if(!ok)dropTrusted(saved);
            successful=ok;
            if(ok&&cached&&picturesAlreadyInstalled){
                finish(current,false,true,"本地资源已就绪");
            }else finish(current,false,ok,ok?"资源已更新":"资源包不匹配，可手动导入");
        }catch(Exception failure){
            indexLoadState=null;
            if(!(failure instanceof WaitingForIndexKey))dropTrusted(saved);
            if(active(current)&&manualWork!=current&&needed(current)){
                if (failure instanceof WaitingForIndexKey) {
                    waiting=true;
                    synchronized (ResourceUpdates.class) {
                        if(!active(current)||manualWork==current)return;
                        awaitingIndexKey=current;
                        progress = new ResourceDownloadCache.Progress(
                                ResourceDownloadCache.Stage.WAITING, "", 0, 0, 0,
                                ResourceDownloadCache.Unit.UNKNOWN, "等待结构索引授权");
                        status = "等待结构索引授权";
                    }
                } else {
                    corrupt = failure instanceof ResourceDownloadCache.CorruptResourceException;
                    finish(current,false,false,"资源下载或校验失败，将重试 · /oledaresources");
                    System.out.println("[Oleda][resources] " + failure.getClass().getSimpleName() + ": " + failure.getMessage());
                }
            }
        }finally{
            synchronized(ResourceUpdates.class){
                if(active(current)&&manualWork!=current){
                    if(waiting||successful){nextAttempt=0;attempts=0;corruptAttempts=0;}
                    else if(corrupt&&++corruptAttempts>=CORRUPT_RETRY_LIMIT){
                        // 整包已经下完却对不上:再下多少次都一样。停掉自动重试,等换包、重启或手动导入。
                        nextAttempt=Long.MAX_VALUE;
                        finish(current,false,false,"资源包连续校验失败，已停止自动重试 · /oledaresources");
                    }
                    else nextAttempt=System.nanoTime()+TimeUnit.SECONDS.toNanos(15L<<Math.min(attempts++,4));
                    if(!waiting)awaitingIndexKey=null;
                }
            }
        }
    }

    /** 未校验读出来的资源包装不上:丢弃它,下一次尝试走完整校验(校验不过会重新下载)。 */
    private static void dropTrusted(CombinedResourcePack.Verified trusted){
        if(trusted==null||!trusted.trusted())return;
        synchronized(ResourceUpdates.class){if(verifiedPack==trusted)verifiedPack=null;}
        System.out.println("[Oleda][resources] 未校验的资源包无法使用，已退回完整校验");
    }

    private static boolean install(Offer current,Path file,boolean manual)throws Exception{
        return install(current,file,manual,null);
    }

    private static boolean install(Offer current,Path file,boolean manual,CombinedResourcePack prepared)throws Exception{
        synchronized(INSTALL){
            byte[] key;
            synchronized(ResourceUpdates.class){if(!active(current)||!manual&&manualWork==current)return false;key=current.key().clone();}
            try{
                if(!needed(current))return true;
                String source=manual?"手动导入":progress==null?"":progress.source();
                var active=(java.util.function.BooleanSupplier)()->active(current)&&(manual||manualWork!=current);
                var combined=current.combined();
                if(combined==null){
                    long expected=manual?Files.size(file):current.distribution().bytes();
                    if(expected<33||expected>ResourceDownloadCache.MAX_BYTES)return false;
                    byte[] blob=new byte[(int)expected];
                    report(current,manual,ResourceDownloadCache.Stage.VERIFYING,source,0,expected,ResourceDownloadCache.Unit.BYTES,"读取待校验的资源包");
                    try(var input=new java.io.DataInputStream(Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS))){
                        for(int offset=0;offset<blob.length;){
                            if(!active.getAsBoolean())return false;
                            int size=Math.min(128*1024,blob.length-offset);
                            input.readFully(blob,offset,size);offset+=size;
                            report(current,manual,ResourceDownloadCache.Stage.VERIFYING,source,offset,expected,ResourceDownloadCache.Unit.BYTES,"读取待校验的资源包");
                        }
                        if(input.read()!=-1)return false;
                    }
                    return installPictures(current,blob,key,source,manual,active);
                }
                var manifest=combined.download();
                var pack=prepared;
                if(pack==null){
                    report(current,manual,ResourceDownloadCache.Stage.VERIFYING,source,0,manifest.bytes(),ResourceDownloadCache.Unit.BYTES,"校验资源包与组件");
                    pack=CombinedResourcePack.read(file,manifest.bytes(),manifest.sha256(),current.hash(),
                            combined.structureSha256(),combined.uiAssetsSha256(),active,
                            done->report(current,manual,ResourceDownloadCache.Stage.VERIFYING,
                                    source,done,manifest.bytes(),ResourceDownloadCache.Unit.BYTES,"校验资源包与组件"));
                }
                byte[] sessionKey=SecureSession.dataKey();
                if(sessionKey==null||SecureSession.dataKeyVersion()!=combined.structureVersion())
                    throw new WaitingForIndexKey();
                byte[] indexKey=sessionKey.clone();
                String keyHash;
                WorldgenData data;
                try (var ui=combined.uiAssetsSha256()!=null&&!CloudUiAssets.installed(combined.uiAssetsSha256())
                        ?CloudUiAssets.prepare(pack.uiAssets(),indexKey,combined.uiAssetsSha256(),active,
                                value->report(current,manual,value.stage(),source,value.completed(),value.total(),
                                        value.unit(),value.task())):null) {
                    keyHash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(indexKey));
                    var saved=preparedIndex;
                    if(saved!=null&&saved.keyHash().equals(keyHash)
                            &&saved.index().version()==combined.structureVersion()
                            &&saved.index().sha256().equals(combined.structureSha256()))
                        data=saved.index().data();
                    else try(var decrypted=OfflinePackageCodec.openStream(new java.io.ByteArrayInputStream(pack.structure()),indexKey)){
                        indexLoadState=new IndexLoadState(combined.structureVersion(),
                                new WorldgenData.LoadProgress(WorldgenData.LoadStage.OPENING,0,-1,0,
                                        pack.structure().length));
                        long parseStarted=System.currentTimeMillis();
                        data=WorldgenData.load(decrypted,pack.structure().length,phase->{
                            if (!active.getAsBoolean()) throw new CancellationException();
                            indexLoadState=new IndexLoadState(combined.structureVersion(),phase);
                            String task=switch(phase.stage()){
                                case WAITING_FOR_SOURCE->"等待资源源";
                                case OPENING->"解密结构与群系资源";
                                case STRUCTURES->"解析结构坐标";
                                case BIOMES->"解析群系网格";
                                case CATALOG->"读取结构与群系目录";
                                case VALIDATING->"校验索引覆盖清单";
                                case VALIDATED->"应用结构与群系索引";
                            };
                            boolean sourceBytes = phase.sourceTotal() > 0
                                    && (phase.stage() == WorldgenData.LoadStage.OPENING
                                    || phase.stage() == WorldgenData.LoadStage.STRUCTURES
                                    || phase.stage() == WorldgenData.LoadStage.BIOMES);
                            report(current,manual,ResourceDownloadCache.Stage.APPLYING,source,
                                    sourceBytes ? phase.sourceProcessed() : phase.processed(),
                                    sourceBytes ? phase.sourceTotal() : phase.total(),
                                    sourceBytes ? ResourceDownloadCache.Unit.BYTES
                                            : ResourceDownloadCache.Unit.ITEMS,
                                    task);
                        });
                        System.out.println("[Oleda][resources] 结构与群系索引解析完成："+data.totalStructures()
                                +" 个结构，"+(System.currentTimeMillis()-parseStarted)+" ms");
                    }
                    if(manual){
                        report(current,true,ResourceDownloadCache.Stage.APPLYING,source,0,-1,ResourceDownloadCache.Unit.UNKNOWN,"写入已校验的共享缓存");
                        pack.cache(sharedCache(),manifest.sha256(),active);
                    }
                    try(var pictures=!current.resources().equals(Waypoints.resourceHash())
                            ?preparePictures(current,pack.pictures(),key,source,manual,active):null){
                        // Match SecureSession.clear's lock order. No component is published until all preparations pass.
                        synchronized(Waypoints.class){
                            synchronized(ResourceUpdates.class){
                                boolean published=false;
                                try{
                                    if(!active.getAsBoolean()||!hasIndexKey(current))return false;
                                    if(pictures!=null&&!pictures.commit(active))return false;
                                    if(ui!=null&&!ui.commit(active))return false;
                                    if(!active.getAsBoolean()||!hasIndexKey(current))return false;
                                    var loaded=new Index(combined.structureVersion(),combined.structureSha256(),data);
                                    preparedIndex=new PreparedIndex(loaded,keyHash);
                                    index=loaded;
                                    indexLoadState=null;
                                    published=true;
                                    return true;
                                }finally{
                                    if(!published)rollbackPrepared(ui,pictures);
                                }
                            }
                        }
                    }
                }finally{Arrays.fill(indexKey,(byte)0);}
            }finally{Arrays.fill(key,(byte)0);}
        }
    }
    private static Waypoints.PreparedResources preparePictures(Offer current,byte[] blob,byte[] key,String source,
                                           boolean manual,java.util.function.BooleanSupplier active)throws java.io.IOException{
        report(current,manual,ResourceDownloadCache.Stage.APPLYING,source,0,-1,ResourceDownloadCache.Unit.UNKNOWN,"解密点位图片");
        return Waypoints.prepareResources(current.config(),blob,key,current.version(),current.hash(),active,
                done->report(current,manual,ResourceDownloadCache.Stage.VERIFYING,source,done,-1,
                        ResourceDownloadCache.Unit.ITEMS,"校验点位图片"));
    }
    private static boolean installPictures(Offer current,byte[] blob,byte[] key,String source,boolean manual,
                                           java.util.function.BooleanSupplier active)throws Exception{
        try(var pictures=preparePictures(current,blob,key,source,manual,active)){
            synchronized(Waypoints.class){
                synchronized(ResourceUpdates.class){
                    return active.getAsBoolean()&&pictures.commit(active);
                }
            }
        }
    }
    private static void rollbackPrepared(CloudUiAssets.Prepared ui,Waypoints.PreparedResources pictures)
            throws java.io.IOException{
        java.io.IOException failure=null;
        if(ui!=null)try{ui.rollback();}catch(java.io.IOException error){failure=error;}
        if(pictures!=null)try{pictures.rollback();}catch(java.io.IOException error){
            if(failure==null)failure=error;else failure.addSuppressed(error);
        }
        if(failure!=null)throw failure;
    }

    private static synchronized void updateStatus(Offer current,String message){if(active(current))status=message;}
    private static synchronized void report(Offer current,boolean manual,ResourceDownloadCache.Stage stage,
                                             String source,long done,long total,ResourceDownloadCache.Unit unit,String task){
        if(active(current)&&(manual||manualWork!=current)) {
            var next=new ResourceDownloadCache.Progress(stage,source,done,total,0,unit,task);
            progress=next;
            PRESENTATION.offer(next,System.nanoTime());
        }
    }
    private static synchronized void finish(Offer current,boolean manual,boolean ok,String message){
        if(!active(current)||!manual&&manualWork==current)return;
        status=message;
        long total=current.distribution()==null?-1:current.distribution().bytes();
        long completed=ok?Math.max(0,total):0;
        var stage=ok?ResourceDownloadCache.Stage.READY:ResourceDownloadCache.Stage.FAILED;
        var finalProgress=new ResourceDownloadCache.Progress(stage,progress==null?"":progress.source(),completed,total,0,
                ResourceDownloadCache.Unit.UNKNOWN,ok?"资源校验与应用完成":"资源校验或应用失败");
        progress=finalProgress;
        PRESENTATION.offer(finalProgress,System.nanoTime());
        if(ok) pendingImported=current;
    }

    private static synchronized boolean beginManual(Offer current){
        if(!active(current))return false;
        manualWork=current;
        if(automatic!=null&&!automatic.isDone())automatic.cancel(true);
        return true;
    }
    private static synchronized void endManual(Offer current){
        if(manualWork==current)manualWork=null;
    }
    /** The client tick supplies readiness and a main-thread sender; waiting never consumes the notice. */
    static synchronized boolean deliverNotification(boolean ready,java.util.function.Consumer<String> sender){
        Offer pending=claimNotification(ready);
        if(pending==null)return false;
        sender.accept(notificationMessage(pending));
        return true;
    }
    private static synchronized Offer claimNotification(boolean ready){
        Offer pending=pendingImported;
        if(pending==null)return null;
        if(!active(pending)){pendingImported=null;return null;}
        if(!ready)return null;
        pendingImported=null;
        return pending;
    }
    private static String notificationMessage(Offer pending){
        return pending.combined()==null?"§7[欧乐达] 资源已更新":"§a[欧乐达] 结构索引资源已更新";
    }

    /** A click always preserves the administrator-supplied encrypted package import path. */
    public static void openFolder(){
        FindConfig config=OledaFind.config();
        if(config==null)return;
        Path directory=config.dataDirectory().resolve("resource-import");
        WORK.execute(()->{
            try{
                Files.createDirectories(directory);
                Path readme=directory.resolve("README.txt");
                if(!Files.exists(readme))Files.writeString(readme,
                        "将 .oledapack 或同一版本的全部分卷放入此目录。保持游戏在线，客户端会校验并自动导入。\nhttps://github.com/kelemiao/oleda/releases\n");
                com.mojang.blaze3d.Blaze3D.openPath(directory);
            }catch(Exception failure){System.out.println("[Oleda][resources] 无法打开导入目录");}
        });
    }

    private static void poll(){
        Offer current=offer;
        if(scannedOffer!=current){seen.clear();scannedOffer=current;}
        if(!active(current)||!needed(current))return;
                Path directory=current.config().resolve("resource-import");
        if(!Files.isDirectory(directory))return;
        try{
            if(current.combined()!=null){
                if(SecureSession.dataKey()==null||SecureSession.dataKeyVersion()!=current.combined().structureVersion())return;
                if(pollVolumes(current,directory))return;
            }
        }catch(Exception failure){updateStatus(current,"分卷校验失败，请重新下载损坏的分卷");}
        try(var files=Files.list(directory)){
            for(Path file:files.filter(p->p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".oledapack")).toList()){
                if(Files.isSymbolicLink(file)||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))continue;
                BasicFileAttributes attrs=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(attrs.size()<33||attrs.size()>256L*1024*1024)continue;
                String signature=attrs.size()+":"+attrs.lastModifiedTime();
                String previous=seen.put(file,signature);
                if(!signature.equals(previous))continue; // never race a file still being copied
                if(signature.equals(seen.get(file.resolveSibling(file.getFileName()+".processed"))))continue;
                if(current.combined()!=null&&(SecureSession.dataKey()==null
                        ||SecureSession.dataKeyVersion()!=current.combined().structureVersion()))return;
                if(!beginManual(current))return;
                seen.put(file.resolveSibling(file.getFileName()+".processed"),signature);
                try{
                    boolean ok=install(current,file,true);
                    finish(current,true,ok,ok?"资源已更新":"资源包不匹配，请向管理员重新获取");
                    if(ok)return;
                }catch(Exception failure){
                    finish(current,true,false,"资源校验失败，请重新放入完整资源包");
                }finally{endManual(current);}
            }
        }catch(Exception failure){updateStatus(current,"校验失败，请重新放入资源包");}
    }

    private static boolean pollVolumes(Offer current,Path directory)throws Exception{
        for(var source:current.distribution().sources()){
            if(source.parts().isEmpty())continue;
            var stamp=new StringBuilder();
            boolean complete=true;
            for(var part:source.parts()){
                Path file=directory.resolve(part.file());
                if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)){complete=false;break;}
                var attributes=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(attributes.size()!=part.bytes()){complete=false;break;}
                stamp.append(part.file()).append(':').append(attributes.lastModifiedTime()).append(';');
            }
            if(!complete)continue;
            var marker=directory.resolve(source.parts().getFirst().file()+".volume-set");
            String signature=stamp.toString();
            if(!signature.equals(seen.put(marker,signature)))continue;
            var processed=marker.resolveSibling(marker.getFileName()+".processed");
            if(signature.equals(seen.put(processed,signature)))continue;
            Path scratch=Files.createTempFile("oleda-volume-import-",".part");
            try{
                if(!beginManual(current))return false;
                ResourceDownloadCache.assembleLocal(directory,scratch,source.parts(),()->active(current),
                        p->report(current,true,p.stage(),p.source(),p.completed(),p.total(),p.unit(),p.task()));
                if(install(current,scratch,true)){
                    finish(current,true,true,"资源已更新");return true;
                }
                finish(current,true,false,"合并后的资源包不匹配");
            }catch(Exception failure){
                finish(current,true,false,"分卷校验失败，请重新下载损坏的分卷");
                throw failure;
            }finally{endManual(current);Files.deleteIfExists(scratch);}
        }
        return false;
    }

    static synchronized void clearSession(){
        Offer previous=offer;offer=null;pendingImported=null;awaitingIndexKey=null;
        if(automatic!=null){automatic.cancel(true);automatic=null;}
        if(previous!=null)Arrays.fill(previous.key(),(byte)0);
        index=null;indexLoadState=null;status="有新资源可更新";progress=null;PRESENTATION.reset();
        WORK.execute(seen::clear);
    }
}
