package cn.oleda.find;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 点位数据包客户端（2026-09-21，点位选择界面数据源）。
 *
 * <h2>口径</h2>
 * 玩家进服后 {@link cn.oleda.find.secure.SecureSession} 自动携带本地版本请求一次：
 * 版本一致 → 服务器只回解密密钥；版本不一致 → 回完整加密包 + 密钥。密文包持久化在
 * {@code config/oleda/waypoints.bin}（XFG1 容器，与离线数据同构），密钥只在会话内存中
 * 存在——退出服务器即销毁，本类内存态（点位表 + 图片字节）同时清空；拿到密文而没有
 * 会话密钥解不开任何内容。
 */
public final class Waypoints {

    /** 一个已登记点位（对客户端可见字段）。 */
    public record Point(String id, String type, String name, String builder, String remark,
                        String efficiency, double x, double y, double z, String world, boolean hasImage,
                        String groupId,double order) {
        public Point(String id,String type,String name,String builder,String remark,String efficiency,
                     double x,double y,double z,String world,boolean hasImage) {
            this(id,type,name,builder,remark,efficiency,x,y,z,world,hasImage,"",0);
        }
    }

    public record Group(Point point,String color,boolean hasDestination) {}
    private static volatile List<Group> groups=List.of();
    private static volatile String resourceHash="";
    private static volatile int resourceVersion;
    public record ImageGeometry(int width,int height,int x,int y,int w,int h) {}
    private static volatile Map<String,ImageGeometry> imageGeometry=Map.of();
    public static ImageGeometry imageGeometry(String id){return imageGeometry.get(id);}
    private static volatile JsonObject latestMetadata;
    private static long publicationEpoch;

    public static List<Group> groups(){return groups;}
    public static Group group(String id){
        if(id==null)return null;
        for(Group g:groups)if(g.point().id().equals(id))return g;
        return null;
    }
    public static List<Point> members(String id){
        return points().stream().filter(p->id.equals(p.groupId())).sorted(java.util.Comparator.comparingDouble(Point::order)).toList();
    }
    public static Point destination(String id){
        for(Point p:points())if(p.id().equals(id))return p;
        Group g=group(id);
        return g!=null&&g.hasDestination()&&members(id).isEmpty()?g.point():null;
    }
    public static String resourceHash(){return resourceHash;}
    public static int resourceVersion(){return resourceVersion;}

    /** Signed point metadata replaces lists while retaining every installed image byte. */
    public static synchronized boolean applyMetadata(JsonObject document){
        try {
            if(!document.has("points")||!document.get("points").isJsonArray())return false;
            List<Point> parsed=parsePoints(document.toString().getBytes(StandardCharsets.UTF_8));
            List<Group> parsedGroups=parseGroups(document);
            validateIds(parsed,parsedGroups);
            JsonObject snapshot=new JsonObject();
            snapshot.add("points",document.get("points").deepCopy());
            if(document.has("groups"))snapshot.add("groups",document.get("groups").deepCopy());
            if (parsed.equals(points) && parsedGroups.equals(groups)) { latestMetadata=snapshot; loaded=true; return true; }
            points=List.copyOf(parsed);groups=List.copyOf(parsedGroups);
            latestMetadata=snapshot;loaded=true;storeToken=new Object();publicationEpoch++;
            return true;
        }catch(RuntimeException invalid){return false;}
    }

    private static final String PACKAGE_FILE = "waypoints.bin";
    private static final String META_FILE = "waypoints.meta.json";
    /** 包体积上限（防恶意/损坏包解压炸弹）：zip 明文与单图各设上限。
     *  <p>2026-10-09 主人口径「玩家必须拿到 2000×2000 保底无损原图」：渲染原图单张
     *  ~2–6MB，原 2MB/64MB 会把它们<b>静默丢弃</b>（表现=该机器没图）——放宽到
     *  单图 16MB / 整包 256MB（17 台 × ~6MB ≈ 102MB，仍留着数量级的安全余量）。 */
    private static final long MAX_TOTAL_BYTES = 256L << 20;
    private static final int MAX_ENTRY_BYTES = 16 << 20;

    private static volatile List<Point> points = List.of();
    private static volatile Map<String, byte[]> images = Map.of();
    /**
     * 每张图的内容指纹（{@code 长度:crc32}，装载时顺手算好）：贴图缓存按它做<b>逐图</b>
     * 失效 —— 换包后没变的图继续用现有 GPU 纹理，不再全量重新解码/上传
     * （2026-10-22 用户口径「不要每次全部重新加载」）。
     */
    private static volatile Map<String, Long> imageFp = Map.of();
    private static volatile boolean loaded;
    /**
     * 会话数据令牌：每次「装载成功 / 清空」都换一个全新对象。
     * PgCatalog 的列表缓存与 PgPointTextures 的贴图缓存都按对象同一性失效——
     * 不能用 images 表引用当令牌：空图片表在 JDK 里是 Map.of() 单例，
     * 「无图包 → 无图包」的任何转换引用都不变，缓存永不失效（评审 2026-09-21 抓出）。
     */
    private static volatile Object storeToken = new Object();

    private Waypoints() {
    }

    /** 当前会话的点位表（未同步/已退出服务器时为空表；dev 钩子开着且会话表为空时用本地测试表）。 */
    public static List<Point> points() {
        return effectivePoints();
    }

    /** 会话表与 dev 测试表的合并出口（所有读取方都从这里拿，别直接摸字段）。 */
    private static List<Point> effectivePoints() {
        List<Point> var0 = points;
        if (!var0.isEmpty()) {
            return var0;
        }
        List<Point> var1 = devPoints();
        return var1 != null ? var1 : var0;
    }

    /**
     * 开发/实机验证钩子：JVM 属性 {@code -Doleda.devPoints=<points.json 路径>} 时，从本地文件
     * 读一张点位表（<b>仅在会话表为空时生效</b>）。没连服务器时也能实机验证点位界面；
     * 不设该属性就完全不读盘、无任何入口。
     */
    private static volatile List<Point> devPts;
    private static volatile boolean devPtsTried;

    private static List<Point> devPoints() {
        if (devPtsTried) {
            return devPts;
        }
        String var0 = System.getProperty("oleda.devPoints");
        if (var0 == null || var0.isBlank()) {
            return null;
        }
        synchronized (Waypoints.class) {
            if (!devPtsTried) {
                try {
                    byte[] var1 = Files.readAllBytes(Path.of(var0));
                    devPts = List.copyOf(parsePoints(var1));
                    System.out.println("[Oleda][waypoints] dev 点位表 <- " + var0
                            + "（" + devPts.size() + " 条）");
                } catch (Exception var2) {
                    System.out.println("[Oleda][waypoints] dev 点位表读取失败: " + var2);
                    devPts = null;
                }
                devPtsTried = true;
            }
            return devPts;
        }
    }

    /** 某类型的点位（服务器类型规范值：建筑 / 机器 / 点位）。 */
    public static List<Point> pointsOfType(String type) {        List<Point> out = new ArrayList<>();
        for (Point p : effectivePoints()) {
            if (p.type().equals(type)) out.add(p);
        }
        return out;
    }

    /** 点位图片原始字节（png/jpg）；无图返回 null。图片仅内存态。 */
    public static byte[] image(String id) {
        return images.get(id);
    }

    /**
     * 点位包里是不是确定没有这张图的字节(没这张图,或字节为空)。图片表是不可变快照,这里只是读它,
     * 不拿任何锁,渲染线程可以放心问。橙光点的封面在本机库里、读它要拿锁,不归这里判断,一律返回 false。
     */
    public static boolean packImageMissing(String id) {
        if(id==null||id.startsWith("amber:"))return false;
        byte[] bytes=images.get(id);
        return bytes==null||bytes.length==0;
    }

    /** 会话数据令牌（贴图缓存/列表缓存的失效依据：装载与清空都换新对象）。 */
    public static synchronized void localPointsChanged(){storeToken=new Object();publicationEpoch++;}
    public static Object storeToken() {
        return storeToken;
    }

    /** 当前图片数量（诊断/测试用）。 */
    public static int imageCount() {
        return images.size();
    }

    public static boolean isLoaded() {
        return loaded;
    }

    // ── 磁盘（密文与版本号）────────────────────────────────────────────────

    /** 密文包文件。 */
    public static Path packageFile(Path configDir) {
        return configDir.resolve(PACKAGE_FILE);
    }

    private static Path metaFile(Path configDir) {
        return configDir.resolve(META_FILE);
    }

    /** 本地已持久化的包版本（0=无）。 */
    public static int readLocalVersion(Path configDir) {
        try {
            if (!Files.isRegularFile(metaFile(configDir))) return 0;
            JsonObject o = JsonParser.parseString(Files.readString(metaFile(configDir), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            return o.has("version") ? Math.max(0, o.get("version").getAsInt()) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static final String BUNDLED_PACKAGE = "/assets/oleda/waypoints.bin";
    private static final String BUNDLED_META = "/assets/oleda/waypoints.meta.json";

    private static int bundledVersion() {
        try (var in = Waypoints.class.getResourceAsStream(BUNDLED_META)) {
            if (in == null) return 0;
            return Math.max(0, JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject().get("version").getAsInt());
        } catch (Exception e) {
            return 0;
        }
    }

    /** Advertise only a complete disk cache or the shipped encrypted snapshot. */
    public static int availableVersion(Path configDir) {
        int local = readLocalVersion(configDir);
        // An explicit zero is a rejected cache: force a fresh server package.
        if (local == 0 && Files.isRegularFile(metaFile(configDir))) return 0;
        if (!Files.isRegularFile(packageFile(configDir))) local = 0;
        return Math.max(local, bundledVersion());
    }

    /** Use the exact version accepted by the server; the key never goes on disk. */
    public static boolean applyCached(Path configDir, byte[] key, int version) {
        if (version == readLocalVersion(configDir) && Files.isRegularFile(packageFile(configDir))) {
            System.out.println("[Oleda][waypoints] 使用磁盘缓存 v" + version);
            if (applyLocal(configDir, key)) {resourceVersion=version;return true;}
        }
        if (version != bundledVersion()) return false;
        try (var in = OfflinePackageCodec.openResource(BUNDLED_PACKAGE, key)) {
            System.out.println("[Oleda][waypoints] 使用 Jar 内置快照 v" + version);
            boolean ok=parseZip(in.readAllBytes(), configDir.resolve("image-cache-v1"), key);
            if(ok)resourceVersion=version;return ok;
        } catch (Exception e) {
            System.out.println("[Oleda][waypoints] 内置快照解密/解析失败: " + e);
            return false;
        }
    }

    /** 写版本号（0 = 清除，下次会话请求整包）。 */
    public static void writeLocalVersion(Path configDir, int version) {
        try {
            Files.createDirectories(configDir);
            JsonObject o = new JsonObject();
            o.addProperty("version", Math.max(0, version));
            FindConfig.writeAtomically(metaFile(configDir), o.toString());
        } catch (Exception e) {
            System.out.println("[Oleda][waypoints] 版本号写入失败: " + e);
        }
    }

    // ── 应用（SecureSession 调用）──────────────────────────────────────────

    /** 整包：落盘密文 + 版本，再解密解析。false = 包损坏（调用方清版本号重来）。 */
    public static boolean applyRemoteUpdate(Path configDir, byte[] blob, byte[] key, int version) {
        try {
            Files.createDirectories(configDir);
            Path file = packageFile(configDir);
            Path tmp = configDir.resolve(PACKAGE_FILE + ".tmp");
            Files.write(tmp, blob);
            replaceAtomic(tmp, file);
            writeLocalVersion(configDir, version);
        } catch (Exception e) {
            System.out.println("[Oleda][waypoints] 密文落盘失败: " + e);
            return false;
        }
        return applyLocal(configDir, key);
    }

    /** 本地密文：用会话密钥解密 + 解析（版本一致时的路径）。 */
    public static boolean applyLocal(Path configDir, byte[] key) {
        try (var in = OfflinePackageCodec.open(packageFile(configDir), key)) {
            return parseZip(in.readAllBytes(), configDir.resolve("image-cache-v1"), key);
        } catch (Exception e) {
            System.out.println("[Oleda][waypoints] 本地包解密/解析失败: " + e);
            return false;
        }
    }

    /** 退出服务器：销毁内存态（密文可留，密钥没了就解不开）。 */
    public static synchronized void clearSession() {
        ResourceUpdates.clearSession();
        groups=List.of();resourceHash="";resourceVersion=0;latestMetadata=null;imageGeometry=Map.of();
        points = List.of();
        images = Map.of();
        imageFp = Map.of();
        loaded = false;
        storeToken = new Object(); // 令牌必须换新：空表与空表之间的转换靠它区分
        publicationEpoch++;
    }

    /**
     * 图片内容指纹（装载时算一次，{@code 长度:crc32}）。同一张图在新包里的字节没变，
     * 指纹就相同，贴图缓存可以原地保留；不需要在客户端复算 sha256（装载在侧线程，
     * 但 100MB 级图片逐张全量哈希仍是浪费——CRC32 足够区分内容变化）。
     */
    private static long fingerprint(byte[] data) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(data, 0, data.length);
        return (long) data.length << 32 | (crc.getValue() & 0xFFFFFFFFL);
    }

    /**
     * 某张图的内容指纹；无图/旧数据返回 0（调用方按「不能复用」处理）。
     */
    public static long imageFingerprint(String id) {
        Long v = imageFp.get(id);
        return v == null ? 0L : v;
    }

    /** 对一段图片字节算同样的指纹（贴图解码线程按「真正解码的那份字节」核对）。 */
    public static long fingerprintOf(byte[] data) {
        return data == null || data.length == 0 ? 0L : fingerprint(data);
    }

    /** 当前所有图片指纹的快照（测试/诊断用）。 */
    static Map<String, Long> imageFingerprints() {
        return imageFp;
    }

    // ── zip 解析 ───────────────────────────────────────────────────────────

    static boolean parseZip(byte[] zipBytes) {
        return parseZip(zipBytes, null, null);
    }

    private record Parsed(List<Point> points,List<Group> groups,Map<String,byte[]> images,
                          Map<String,Long> fingerprints,String resourceHash,Map<String,ImageGeometry> geometry) {}

    static boolean parseZip(byte[] zipBytes, Path imageCache, byte[] key) {
        Parsed parsed=decodeZip(zipBytes,imageCache,key,false,()->true,n->{});
        if(parsed==null)return false;
        synchronized(Waypoints.class){publish(parsed);}
        return true;
    }

    private static void publish(Parsed parsed){
        points=parsed.points();groups=parsed.groups();images=parsed.images();imageFp=parsed.fingerprints();
        resourceHash=parsed.resourceHash();imageGeometry=parsed.geometry();loaded=true;storeToken=new Object();publicationEpoch++;
    }

    private static Parsed decodeZip(byte[] zipBytes,Path imageCache,byte[] key,boolean strict,
                                    java.util.function.BooleanSupplier active,java.util.function.IntConsumer checkedImages) {
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            List<Point> pts = null;
            List<Group> grps=List.of();String hash="";Map<String,ImageGeometry> geometry=Map.of();
            java.util.Set<String> entries=new java.util.HashSet<>();int entryCount=0;
            Map<String, byte[]> imgs = new HashMap<>();
            long total = 0;
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if(!active.getAsBoolean())return null;
                String name = e.getName();
                if (e.isDirectory()) continue;
                if(++entryCount>4096||!entries.add(name))return null;
                if(name.contains("..")||name.contains("\\")||name.startsWith("/")){if(strict)return null;continue;}
                if ("points.json".equals(name)) {
                    byte[] data = readCapped(zin, MAX_ENTRY_BYTES);
                    if (data == null) return null;
                    total += data.length;
                    pts = parsePoints(data);
                    JsonObject doc=JsonParser.parseString(new String(data,StandardCharsets.UTF_8)).getAsJsonObject();
                    grps=parseGroups(doc);hash=str(doc,"resourceHash");geometry=parseGeometry(doc);
                } else if (name.startsWith("images/")) {
                    byte[] data = readCapped(zin, MAX_ENTRY_BYTES);
                    if (data == null) {if(strict)return null;continue;} // imports reject partial resources; old packages retain fallback compatibility
                    total += data.length;
                    String fn = name.substring("images/".length());
                    int dot = fn.lastIndexOf('.');
                    String id = dot > 0 ? fn.substring(0, dot) : fn;
                    if (id.matches("[A-Za-z0-9-]{1,64}")) {
                        if (name.endsWith(".webp")) data = LosslessImageCache.png(data, imageCache, key);
                        if(strict&&!validImage(data))return null;
                        if(imgs.putIfAbsent(id, data)!=null)return null;
                        checkedImages.accept(imgs.size());
                    }
                }
                if (total > MAX_TOTAL_BYTES) return null;
            }
            if (pts == null) return null;
            validateIds(pts,grps);
            if(strict){
                for(Point point:pts)if(point.hasImage()&&!imgs.containsKey(point.id()))return null;
                for(Group group:grps)if(group.point().hasImage()&&!imgs.containsKey(group.point().id()))return null;
            }
            Map<String, Long> fps = new HashMap<>(imgs.size() * 2);
            for (Map.Entry<String, byte[]> en : imgs.entrySet()) {
                fps.put(en.getKey(), fingerprint(en.getValue()));
            }
            return new Parsed(List.copyOf(pts),List.copyOf(grps),Map.copyOf(imgs),Map.copyOf(fps),hash,geometry);
        } catch (Exception e) {
            System.out.println("[Oleda][waypoints] 包解析失败: " + e);
            return null;
        }
    }

    /** Validate actual pixels before committing an authenticated user import. */
    private static boolean validImage(byte[] data)throws java.io.IOException {
        try(var input=javax.imageio.ImageIO.createImageInputStream(new ByteArrayInputStream(data))){
            var readers=javax.imageio.ImageIO.getImageReaders(input);
            if(!readers.hasNext())return false;
            var reader=readers.next();
            try {
                reader.setInput(input,true,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w<1||h<1||w>8192||h>8192||(long)w*h>32_000_000)return false;
                var image=reader.read(0);
                if(image==null)return false;
                image.flush();return true;
            }finally{reader.dispose();}
        }
    }

    /** 读到上限为止；超限返回 null（不把损坏包读爆内存）。 */
    private static byte[] readCapped(ZipInputStream zin, int cap) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = zin.read(buf)) > 0) {
            if (out.size() + n > cap) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static List<Point> parsePoints(byte[] json) {
        List<Point> out = new ArrayList<>();
        JsonObject root = JsonParser.parseString(new String(json, StandardCharsets.UTF_8)).getAsJsonObject();
        if (!root.has("points") || !root.get("points").isJsonArray()) return out;
        for (var el : root.getAsJsonArray("points")) {
            if (!el.isJsonObject()) continue;
            JsonObject p = el.getAsJsonObject();
            String id = str(p, "id");
            if (!id.matches("[A-Za-z0-9-]{1,64}")) continue;
            out.add(new Point(
                    id,
                    str(p, "type"),
                    str(p, "name"),
                    str(p, "builder"),
                    str(p, "remark"),
                    str(p, "efficiency"),
                    num(p, "x"),
                    num(p, "y"),
                    num(p, "z"),
                    str(p, "world"),
                    p.has("image") && p.get("image").isJsonPrimitive(),
                    str(p,"groupId"),p.has("order")?num(p,"order"):out.size()));
        }
        return out;
    }

    private static List<Group> parseGroups(JsonObject root){
        if(!root.has("groups")||!root.get("groups").isJsonArray())return List.of();
        List<Group> out=new ArrayList<>();
        for(var element:root.getAsJsonArray("groups")){
            if(!element.isJsonObject())continue;
            JsonObject g=element.getAsJsonObject();
            JsonObject wrapper=new JsonObject();var array=new com.google.gson.JsonArray();array.add(g);wrapper.add("points",array);
            List<Point> parsed=parsePoints(wrapper.toString().getBytes(StandardCharsets.UTF_8));
            if(parsed.isEmpty())continue;
            boolean destination=g.has("hasDestination")?g.get("hasDestination").getAsBoolean():g.has("x")&&g.has("y")&&g.has("z");
            out.add(new Group(parsed.getFirst(),str(g,"color"),destination));
        }
        return List.copyOf(out);
    }

    private static Map<String,ImageGeometry> parseGeometry(JsonObject document) {
        if(!document.has("imageGeometry"))return Map.of();
        Map<String,ImageGeometry> out=new HashMap<>();
        for(var entry:document.getAsJsonObject("imageGeometry").entrySet()) {
            var a=entry.getValue().getAsJsonArray();
            if(a.size()!=6)throw new IllegalArgumentException("image geometry");
            ImageGeometry g=new ImageGeometry(a.get(0).getAsInt(),a.get(1).getAsInt(),a.get(2).getAsInt(),a.get(3).getAsInt(),a.get(4).getAsInt(),a.get(5).getAsInt());
            if(g.width()<1||g.height()<1||g.width()>8192||g.height()>8192||g.x()<0||g.y()<0||g.w()<1||g.h()<1||g.x()+g.w()>g.width()||g.y()+g.h()>g.height())throw new IllegalArgumentException("image bounds");
            out.put(entry.getKey(),g);
        }
        return Map.copyOf(out);
    }

    private static void validateIds(List<Point> pts,List<Group> grps) {
        java.util.Set<String> ids=new java.util.HashSet<>();
        for(Point point:pts)if(!ids.add(point.id()))throw new IllegalArgumentException("duplicate point id");
        for(Group group:grps)if(!ids.add(group.point().id()))throw new IllegalArgumentException("duplicate group id");
    }

    /** Fully decode and stage resources without changing the current store, version or disk cache. */
    public static PreparedResources prepareResources(Path configDir, byte[] blob, byte[] key, int version,
            String sha256, java.util.function.BooleanSupplier active,
            java.util.function.IntConsumer checkedImages) throws IOException {
        final long epoch;
        final JsonObject metadata;
        synchronized (Waypoints.class) {
            epoch = publicationEpoch;
            metadata = latestMetadata;
        }
        if (blob == null || blob.length < 33 || blob.length > MAX_TOTAL_BYTES || version < 0
                || sha256 == null || !sha256.matches("[a-fA-F0-9]{64}") || !active.getAsBoolean())
            throw new InvalidResources("Invalid or cancelled waypoint resources");
        String hash;
        try { hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(blob)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        if (!hash.equalsIgnoreCase(sha256)) throw new InvalidResources("Waypoint resource digest mismatch");
        byte[] zip;
        try (var in = OfflinePackageCodec.openStream(new ByteArrayInputStream(blob), key)) {
            zip = in.readNBytes((int) MAX_TOTAL_BYTES + 1);
            if (zip.length > MAX_TOTAL_BYTES) throw new InvalidResources("Waypoint resource size exceeds limit");
        }
        if (!active.getAsBoolean()) throw new InvalidResources("Waypoint preparation cancelled");
        Files.createDirectories(configDir);
        Path temporary = Files.createTempDirectory(configDir, "waypoints-prepared-");
        try {
            // WebP cache misses are written only inside this transaction's staging directory.
            Parsed parsed = decodeZip(zip, temporary.resolve("image-cache-v1"), key, true, active, checkedImages);
            if (parsed == null || !active.getAsBoolean()) throw new InvalidResources("Invalid or cancelled waypoint images");
            if (metadata != null) {
                List<Point> overlayPoints = parsePoints(metadata.toString().getBytes(StandardCharsets.UTF_8));
                List<Group> overlayGroups = parseGroups(metadata);
                validateIds(overlayPoints, overlayGroups);
                parsed = new Parsed(List.copyOf(overlayPoints), List.copyOf(overlayGroups), parsed.images(),
                        parsed.fingerprints(), parsed.resourceHash(), parsed.geometry());
            }
            Files.write(temporary.resolve(PACKAGE_FILE), blob);
            Files.writeString(temporary.resolve(META_FILE), "{\"version\":" + version + "}", StandardCharsets.UTF_8);
            if (!active.getAsBoolean()) throw new InvalidResources("Waypoint preparation cancelled");
            return new PreparedResources(configDir, temporary, parsed, version, epoch, metadata);
        } catch (IOException | RuntimeException failure) {
            try { deletePreparedTree(temporary); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            if (failure instanceof IOException io) throw io;
            throw new IOException("Waypoint resource preparation failed", failure);
        }
    }

    /** Staged plaintext stays in memory; disk staging contains only encrypted packages and image caches. */
    public static final class PreparedResources implements AutoCloseable {
        private final Path temporary;
        private final Parsed parsed;
        private final int version;
        private final long epoch;
        private final JsonObject metadata;
        private final RetainedPath packagePath;
        private final RetainedPath versionPath;
        private final RetainedPath imageCache;
        private Parsed previous;
        private JsonObject previousMetadata;
        private int previousVersion;
        private boolean previousLoaded;
        private long committedEpoch;
        private boolean committed;
        private boolean rolledBack;
        private boolean closed;

        private PreparedResources(Path configDir, Path temporary, Parsed parsed, int version,
                                  long epoch, JsonObject metadata) {
            this.temporary = temporary; this.parsed = parsed; this.version = version;
            this.epoch = epoch; this.metadata = metadata;
            packagePath = new RetainedPath(temporary.resolve(PACKAGE_FILE), packageFile(configDir),
                    temporary.resolve("previous-package"), false);
            versionPath = new RetainedPath(temporary.resolve(META_FILE), metaFile(configDir),
                    temporary.resolve("previous-version"), false);
            imageCache = new RetainedPath(temporary.resolve("image-cache-v1"), configDir.resolve("image-cache-v1"),
                    temporary.resolve("previous-images"), true);
        }

        /** Only moves validated bytes and publishes the prepared store, under the Waypoints monitor. */
        public boolean commit(java.util.function.BooleanSupplier active) throws IOException {
            synchronized (Waypoints.class) {
                if (closed || committed || rolledBack || !active.getAsBoolean()
                        || epoch != publicationEpoch || metadata != latestMetadata) return false;
                previous = new Parsed(points, groups, images, imageFp, resourceHash, imageGeometry);
                previousMetadata = latestMetadata; previousVersion = resourceVersion; previousLoaded = loaded;
                try {
                    packagePath.install();
                    versionPath.install();
                    if (Files.exists(imageCache.staged, java.nio.file.LinkOption.NOFOLLOW_LINKS)) imageCache.install();
                    if (!active.getAsBoolean() || epoch != publicationEpoch || metadata != latestMetadata) {
                        restoreFiles();
                        rolledBack = true;
                        return false;
                    }
                    publish(parsed);
                    resourceVersion = version;
                    committedEpoch = publicationEpoch;
                    committed = true;
                    return true;
                } catch (IOException | RuntimeException failure) {
                    try { restoreFiles(); } catch (IOException rollback) { failure.addSuppressed(rollback); }
                    throw failure;
                }
            }
        }

        public void rollback() throws IOException {
            synchronized (Waypoints.class) {
                if (rolledBack) return;
                if (closed) throw new IOException("Waypoint preparation is closed");
                if (committed && committedEpoch != publicationEpoch)
                    throw new IOException("Cannot roll back a superseded waypoint publication");
                restoreFiles();
                if (committed) {
                    publish(previous);
                    latestMetadata = previousMetadata; resourceVersion = previousVersion; loaded = previousLoaded;
                }
                committed = false;
                rolledBack = true;
            }
        }

        private void restoreFiles() throws IOException {
            IOException failure = null;
            for (RetainedPath path : new RetainedPath[]{imageCache, versionPath, packagePath}) {
                try { path.restore(); }
                catch (IOException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
            }
            if (failure != null) throw failure;
        }

        /** Keep a successful publication; only discard staging and retained previous files. */
        @Override public void close() throws IOException {
            synchronized (Waypoints.class) {
                if (closed) return;
                if (!committed && (packagePath.changed() || versionPath.changed() || imageCache.changed()))
                    throw new IOException("Waypoint recovery is incomplete; retained backup at " + temporary);
                deletePreparedTree(temporary);
                closed = true;
            }
        }
    }

    /** A reversible rename keeps the exact old bytes and metadata until the aggregate succeeds. */
    private static final class RetainedPath {
        private final Path staged, target, backup;
        private final boolean directory;
        private boolean previousMoved, replacementMoved;

        private RetainedPath(Path staged, Path target, Path backup, boolean directory) {
            this.staged = staged; this.target = target; this.backup = backup; this.directory = directory;
        }

        private void install() throws IOException {
            if (Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                boolean expectedType = directory ? Files.isDirectory(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        : Files.isRegularFile(target, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                if (!expectedType) throw new IOException("Unexpected waypoint cache path: " + target.getFileName());
                replaceAtomic(target, backup);
                previousMoved = true;
            }
            replaceAtomic(staged, target);
            replacementMoved = true;
        }

        private void restore() throws IOException {
            if (replacementMoved) { replaceAtomic(target, staged); replacementMoved = false; }
            if (previousMoved) { replaceAtomic(backup, target); previousMoved = false; }
        }

        private boolean changed() { return previousMoved || replacementMoved; }
    }

    public static boolean commitResources(PreparedResources prepared, java.util.function.BooleanSupplier active)
            throws IOException {
        return prepared.commit(active);
    }

    /** Compatibility wrapper retaining the existing boolean validation and checked I/O failure behavior. */
    public static boolean importResources(Path configDir, byte[] blob, byte[] key, int version, String sha256,
            java.util.function.BooleanSupplier active) throws Exception {
        return importResources(configDir, blob, key, version, sha256, active, n -> {});
    }

    public static boolean importResources(Path configDir, byte[] blob, byte[] key, int version, String sha256,
            java.util.function.BooleanSupplier active, java.util.function.IntConsumer checkedImages) throws Exception {
        try (PreparedResources prepared = prepareResources(configDir, blob, key, version, sha256, active, checkedImages)) {
            return prepared.commit(active);
        } catch (InvalidResources invalid) { return false; }
    }

    private static void deletePreparedTree(Path directory) throws IOException {
        if (!Files.exists(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.walk(directory)) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }

    private static final class InvalidResources extends IOException {
        private InvalidResources(String message) { super(message); }
    }

    private static void replaceAtomic(Path source,Path target)throws java.io.IOException {
        try{Files.move(source,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        catch(java.nio.file.AtomicMoveNotSupportedException ignored){Files.move(source,target,StandardCopyOption.REPLACE_EXISTING);}
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static double num(JsonObject o, String key) {
        try {
            double value=o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsDouble() : 0.0;
            if(!Double.isFinite(value))throw new IllegalArgumentException("non-finite coordinate");
            return value;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid numeric field: "+key,e);
        }
    }
}
