package cn.oleda.find.town;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 小镇传送点（2026-09-24）——客户端本地状态与持久化。
 *
 * <h2>要解决的问题</h2>
 * 玩家在服务器里带小镇归属（椰汁橙 / 潮汐亭 / 拉特兰 / …）。做三维快速移动前要像 bot 一样
 * 比对可用的传送点（自己的 home、小镇 phome/ts），目标够远就先跳一脚再飞剩下的。
 * 其中「椰汁橙 / 潮汐亭」有 bot 自己的点位表（nk12 / nk34 两组，云端下发）；
 * <b>其它小镇</b>的点位靠玩家自己在游戏里用出来：
 * <ul>
 *   <li>玩家敲 {@code /home} / {@code /phome 名字} / {@code /ts} 并真的被传送 → 由
 *       {@link TownCommandWatcher} 抓下落点坐标；</li>
 *   <li>本地按「小镇 → phome 名字 / ts → 坐标」建档（同小镇玩家共享语义，靠云端汇总）；</li>
 *   <li>通过 {@code /v1/fast-arrivals/town-points/report} 上报云端，同小镇后续玩家从
 *       {@link #applyCloud} 拿到别人攒的档案。</li>
 * </ul>
 *
 * <h2>两级数据</h2>
 * <ul>
 *   <li><b>持久</b>（config/oleda/town-points.json）：自己抓的 home、云端档案的本地缓存、
 *       小镇归属（识别或手动配置）、每日提示的日期、未送达的上报队列（outbox）。</li>
 *   <li><b>会话</b>（进服同步后才有，退出即清）：云端下发的小镇名单 / bot 点位 / bot 快照。</li>
 * </ul>
 *
 * <p>本类只在客户端主线程读写；持久化失败只记日志，绝不让异常冒到调用方（飞行流程的红线）。
 */
public final class TownPoints {

    private static final String FILE_NAME = "town-points.json";
    /** 两个有 bot 点位表的小镇（位置表：椰汁橙=nk12、潮汐亭=nk34）。 */
    public static final String TOWN_NZ = "椰汁橙";
    public static final String TOWN_CXT = "潮汐亭";

    /** 一条存档点位。 */
    public record Entry(double x, double y, double z, String dimension, long at) {}

    /** 一个小镇的档案：统一 /ts 落点 + 若干 phome。 */
    public record TownRecord(Entry ts, Map<String, Entry> phomes) {}

    /** An enclosure report. Public registered points remain server-pending, not locally blacklisted. */
    public static final class ClosedTownPoint {
        public String kind;
        public String name;
        public String pointKey;
        public String command;
        public double x, y, z;
        public String dimension;
        public long at;
        public int attempts;

        public ClosedTownPoint(String kind, String name, String pointKey, String command,
                               double x, double y, double z, String dimension, long at, int attempts) {
            this.kind = kind;
            this.name = name;
            this.pointKey = pointKey == null ? "" : pointKey;
            this.command = command == null ? "" : command;
            this.x = x;
            this.y = y;
            this.z = z;
            this.dimension = dimension == null ? "" : dimension;
            this.at = at;
            this.attempts = attempts;
        }

        public String kind() { return kind; }
        public String name() { return name; }
        public String pointKey() { return pointKey; }
        public String command() { return command; }
        public double x() { return x; }
        public double y() { return y; }
        public double z() { return z; }
        public String dimension() { return dimension; }
        public long at() { return at; }
        public int attempts() { return attempts; }
    }

    public static final java.util.Set<String> ENCLOSURE_KINDS =
            java.util.Set.of("phome", "ts", "home", "relay");

    /** 云端 bot 点位（带 recordedPosition 的橙光点）。 */
    public record CloudPoint(String key, String name, String group, String method, String arg,
                             double x, double y, double z, String dimension, boolean destinationOnly) {
        public CloudPoint(String key, String name, String group, String method, String arg,
                          double x, double y, double z, String dimension) {
            this(key, name, group, method, arg, x, y, z, dimension, false);
        }

        public boolean walkOnly() {
            return destinationOnly;
        }
    }

    /** 云端 bot 快照（含网页地图坐标）。 */
    public record BotInfo(String id, String name, boolean online, String status,
                          Double x, Double y, Double z) {}

    /** 待上报的一条（outbox；town 允许为空，flush 时用当前已知小镇补齐）。 */
    public static final class Pending {
        public String kind = "ts";
        public String town = "";
        public String name = "";
        public double x, y, z;
        public String dimension = "";
        public long at;
        public int attempts;

        public boolean sameAs(Pending o) {
            return o != null && kind.equals(o.kind) && name.equals(o.name)
                    && Math.abs(x - o.x) < 1e-3 && Math.abs(z - o.z) < 1e-3 && dimension.equals(o.dimension);
        }
    }

    // ── 持久状态 ────────────────────────────────────────────────────────────
    private static String town = "";
    private static String lastWarnDate = "";
    private static final Map<String, Entry> homes = new LinkedHashMap<>();
    private static final Map<String, java.util.Set<String>> closedHomes = new LinkedHashMap<>();
    private static final Map<String, java.util.Set<String>> closedTownPoints = new LinkedHashMap<>();
    private static final List<ClosedTownPoint> enclosureOutbox = new ArrayList<>();
    private static final Map<String, TownRecord> archive = new LinkedHashMap<>();
    private static final List<Pending> outbox = new ArrayList<>();
    private static boolean dirty;

    // ── 会话状态（进服同步）────────────────────────────────────────────────
    private static volatile List<String> knownTowns = List.of();
    private static volatile List<CloudPoint> botPoints = List.of();
    private static volatile List<BotInfo> bots = List.of();
    private static volatile boolean cloudLoaded;
    /**
     * 本场游戏里「发了命令但没发生位移」的传送点（命令串 → 一次都没成功）。
     * 点位比对要选够远的点，位移必然 ≥200 格、一定抓得到；抓不到就是这条命令真传不动
     * （名字被改 / 没权限 / 插件不认）。只清会话，不落盘 —— 免得一次卡顿把点位永久拉黑。
     */
    private static final java.util.Set<String> deadTeleports = new java.util.LinkedHashSet<>();

    /** 记一条传不动点位（会话内不再选它）。 */
    public static void markTeleportDead(String command) {
        if (command == null || command.isBlank()) return;
        if (deadTeleports.add(command.trim())) {
            System.out.println("[Oleda][town] 传送点标记为无效(本场不再选): /" + command.trim());
        }
    }

    public static boolean isTeleportDead(String command) {
        return command != null && deadTeleports.contains(command.trim());
    }

    public static java.util.Set<String> deadTeleports() {
        return java.util.Collections.unmodifiableSet(deadTeleports);
    }

    private TownPoints() {}

    // ── 读取 ───────────────────────────────────────────────────────────────

    /** 当前小镇归属（手动配置优先，其次识别结果；空 = 认不出来）。 */
    public static String town() {
        var cfg = cn.oleda.find.OledaFind.config();
        if (cfg != null && cfg.myTown != null && !cfg.myTown.isBlank()) {
            return cfg.myTown.trim();
        }
        return town;
    }

    /** 自动识别出来的小镇（不含手动配置；识别只在进服同步后有效）。 */
    public static String detectedTown() {
        return town;
    }

    /** 识别结果落位（云端校验通过后由 SecureSession 调用）。 */
    public static void setDetectedTown(String name) {
        String v = name == null ? "" : name.trim();
        if (!v.equals(town)) {
            town = v;
            dirty = true;
            saveQuietly();
        }
    }

    public static boolean isSpecialTown() {
        String t = town();
        return TOWN_NZ.equals(t) || TOWN_CXT.equals(t);
    }

    public static List<String> knownTowns() {
        return knownTowns;
    }

    public static List<CloudPoint> botPoints() {
        return botPoints;
    }

    /** Match a manually executed town command to a server-registered public point. */
    public static String registeredCloudPointKey(String kind, String command) {
        String normalized = command == null ? "" : command.trim();
        if (normalized.isEmpty() || botPoints.isEmpty()) return "";
        if ("ts".equals(kind) && "ts".equals(normalized)) {
            return botPoints.stream().filter(p -> "ts".equals(p.method())).map(CloudPoint::key)
                    .findFirst().orElse("");
        }
        if ("phome".equals(kind)) {
            return botPoints.stream()
                    .filter(p -> "phome".equals(p.method())
                            && ("phome " + p.arg()).trim().equalsIgnoreCase(normalized))
                    .map(CloudPoint::key).findFirst().orElse("");
        }
        if ("relay".equals(kind) && normalized.startsWith(TownTransitPlanner.RELAY_PREFIX)) {
            String key = normalized.substring(TownTransitPlanner.RELAY_PREFIX.length());
            return botPoints.stream().map(CloudPoint::key).filter(key::equals).findFirst().orElse("");
        }
        return "";
    }

    public static List<BotInfo> bots() {
        return bots;
    }

    public static boolean cloudLoaded() {
        return cloudLoaded;
    }

    public static Map<String, Entry> homes() {
        return homes;
    }

    private static String homeScope() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc == null) return "";
        var server = mc.getCurrentServer();
        return mc.getUser().getName() + "@" + (server == null ? "" : server.ip.toLowerCase(java.util.Locale.ROOT));
    }

    static boolean isClosedHome(String command) {
        return !closedHomes.isEmpty() && closedHomes.getOrDefault(homeScope(), java.util.Set.of()).contains(command);
    }

    public static boolean markClosedHome(String command) {
        if (!homes.containsKey(command) || !closedHomes.computeIfAbsent(homeScope(), key -> new java.util.LinkedHashSet<>()).add(command)) return false;
        dirty = true;
        saveQuietly();
        return true;
    }

    public static int clearClosedHomes() {
        var removed = closedHomes.remove(homeScope());
        if (removed == null) return 0;
        dirty = true;
        saveQuietly();
        return removed.size();
    }

    private static String townPointScope() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc == null) return "";
        var server = mc.getCurrentServer();
        return (server == null ? "" : server.ip.toLowerCase(java.util.Locale.ROOT));
    }

    /** Auto-blacklist a successfully used third-party phome after enclosure proof. */
    public static boolean markClosedTownPoint(String command) {
        String key = command == null ? "" : command.trim();
        if (key.isEmpty()) return false;
        String scope = townPointScope();
        boolean changed = closedTownPoints.computeIfAbsent(scope, ignored -> new java.util.LinkedHashSet<>()).add(key);
        if (changed) {
            dirty = true;
            saveQuietly();
        }
        return changed;
    }

    public static boolean isClosedTownPoint(String command) {
        return !closedTownPoints.isEmpty()
                && closedTownPoints.getOrDefault(townPointScope(), java.util.Set.of()).contains(command);
    }

    public static void enqueueEnclosureReport(String kind, String pointKey, String command,
                                              double x, double y, double z, String dimension) {
        if (!ENCLOSURE_KINDS.contains(kind)) kind = "phome";
        String key = command == null ? "" : command.trim();
        ClosedTownPoint item = new ClosedTownPoint(kind, key, pointKey == null ? "" : pointKey.trim(), key, x, y, z,
                dimension == null ? "" : dimension, System.currentTimeMillis(), 0);
        for (ClosedTownPoint old : enclosureOutbox) {
            if (old.command().equals(item.command()) && old.kind().equals(item.kind())
                    && old.pointKey().equals(item.pointKey())) {
                // 已经在队列里:不重复入队,也不动它的重试次数(否则同一处被重复发现几次,就把 20 次预算白白耗掉)。
                return;
            }
        }
        enclosureOutbox.add(item);
        dirty = true;
        saveQuietly();
    }

    public static ClosedTownPoint peekEnclosureReport() {
        return enclosureOutbox.isEmpty() ? null : enclosureOutbox.get(0);
    }

    public static void completeEnclosureReport(ClosedTownPoint item) {
        enclosureOutbox.remove(item);
        dirty = true;
        saveQuietly();
    }

    public static void failEnclosureReport(ClosedTownPoint item) {
        item.attempts++;
        dirty = true;
        saveQuietly();
    }

    public static Map<String, TownRecord> archive() {
        return archive;
    }

    public static String lastWarnDate() {
        return lastWarnDate;
    }

    public static void setLastWarnDate(String date) {
        lastWarnDate = date == null ? "" : date;
        dirty = true;
        saveQuietly();
    }

    // ── 记录（Watcher 抓到瞬移后调用）────────────────────────────────────────

    /** 记一条自己的 home（覆盖同名）。 */
    public static void putHome(String name, Entry entry) {
        if (name == null || name.isBlank()) return;
        homes.put(name.trim(), entry);
        dirty = true;
        saveQuietly();
    }

    /** 记一条小镇点位（ts / phome）。town 为空则只进 outbox 等小镇确定后上报。 */
    public static void putTownPoint(String townName, String kind, String name, Entry entry) {
        String t = townName == null ? "" : townName.trim();
        if (!t.isEmpty()) {
            TownRecord record = archive.computeIfAbsent(t, k -> new TownRecord(null, new LinkedHashMap<>()));
            if ("ts".equals(kind)) {
                archive.put(t, new TownRecord(entry, record.phomes()));
            } else if (name != null && !name.isBlank()) {
                record.phomes().put(name.trim(), entry);
            }
        }
        dirty = true;
        saveQuietly();
    }

    /** 云端档案合并（同 key 取 at 更新的那条）。 */
    public static void mergeArchive(String townName, TownRecord remote) {
        if (townName == null || townName.isBlank() || remote == null) return;
        TownRecord mine = archive.computeIfAbsent(townName.trim(),
                k -> new TownRecord(null, new LinkedHashMap<>()));
        Entry ts = remote.ts() != null && (mine.ts() == null || remote.ts().at() >= mine.ts().at())
                ? remote.ts() : mine.ts();
        Map<String, Entry> phomes = new LinkedHashMap<>(mine.phomes());
        if (remote.phomes() != null) {
            for (var e : remote.phomes().entrySet()) {
                Entry old = phomes.get(e.getKey());
                if (old == null || e.getValue().at() >= old.at()) {
                    phomes.put(e.getKey(), e.getValue());
                }
            }
        }
        archive.put(townName.trim(), new TownRecord(ts, phomes));
        dirty = true;
        saveQuietly();
    }

    /** 云端下发的「自己的 home」并回本地（本地没有或云端更新的才覆盖）。 */
    public static void mergeCloudHomes(Map<String, Entry> remote) {
        if (remote == null) return;
        boolean changed = false;
        for (var e : remote.entrySet()) {
            Entry old = homes.get(e.getKey());
            if (old == null || e.getValue().at() > old.at()) {
                homes.put(e.getKey(), e.getValue());
                changed = true;
            }
        }
        if (changed) {
            dirty = true;
            saveQuietly();
        }
    }

    // ── 上报队列 ────────────────────────────────────────────────────────────

    /** 入队一条待上报（去重：同 kind+名字+位置已有就直接返回）。 */
    public static synchronized void enqueueUpload(String kind, String townName, String name,
                                                  double x, double y, double z, String dimension, long at) {
        Pending p = new Pending();
        p.kind = kind;
        p.town = townName == null ? "" : townName.trim();
        p.name = name == null ? "" : name.trim();
        p.x = x;
        p.y = y;
        p.z = z;
        p.dimension = dimension == null ? "" : dimension;
        p.at = at;
        for (Pending old : outbox) {
            if (p.sameAs(old)) {
                old.at = at;
                dirty = true;
                saveQuietly();
                return;
            }
        }
        outbox.add(p);
        dirty = true;
        saveQuietly();
    }

    /** 队首一条（不弹出；成功后由 {@link #completeUpload} 移除）。 */
    public static synchronized Pending peekUpload() {
        return outbox.isEmpty() ? null : outbox.get(0);
    }

    /** 把队首转到队尾（首条暂时发不出去时用，防它挡住后面的）。 */
    public static synchronized void rotateUpload() {
        if (outbox.size() > 1) {
            outbox.add(outbox.remove(0));
        }
    }

    public static synchronized void completeUpload(Pending p) {
        outbox.remove(p);
        dirty = true;
        saveQuietly();
    }

    public static synchronized void failUpload(Pending p) {
        p.attempts++;
        dirty = true;
        saveQuietly();
    }

    public static synchronized int outboxSize() {
        return outbox.size();
    }

    // ── 会话生命周期 ────────────────────────────────────────────────────────

    /** 进服同步成功后灌入云端数据。 */
    public static void applyCloud(List<String> towns, List<CloudPoint> points, List<BotInfo> botList) {
        knownTowns = towns == null ? List.of() : List.copyOf(towns);
        botPoints = points == null ? List.of() : List.copyOf(points);
        bots = botList == null ? List.of() : List.copyOf(botList);
        cloudLoaded = true;
    }

    /** 退出服务器：清会话态（持久档案保留）。 */
    public static void clearSession() {
        knownTowns = List.of();
        botPoints = List.of();
        bots = List.of();
        cloudLoaded = false;
        deadTeleports.clear();
        // Keep persisted auto-blacklists and the pending server-report outbox.
    }

    // ── 持久化 ──────────────────────────────────────────────────────────────

    /** 从 config/oleda/town-points.json 读（不存在 = 空档案）。异常只记日志。 */
    public static void load(Path dir) {
        Path file = dir.resolve(FILE_NAME);
        if (!Files.exists(file)) return;
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            town = str(root, "town");
            lastWarnDate = str(root, "lastWarnDate");
            homes.clear();
            closedHomes.clear();
            closedTownPoints.clear();
            if (root.has("closedHomes") && root.get("closedHomes").isJsonObject()) {
                for (var scope : root.getAsJsonObject("closedHomes").entrySet()) {
                    if (!scope.getValue().isJsonArray()) continue;
                    var commands = new java.util.LinkedHashSet<String>();
                    for (var value : scope.getValue().getAsJsonArray()) {
                        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) commands.add(value.getAsString());
                    }
                    if (!commands.isEmpty()) closedHomes.put(scope.getKey(), commands);
                }
            }
            if (root.has("closedTownPoints") && root.get("closedTownPoints").isJsonObject()) {
                for (var scope : root.getAsJsonObject("closedTownPoints").entrySet()) {
                    if (!scope.getValue().isJsonArray()) continue;
                    var commands = new java.util.LinkedHashSet<String>();
                    for (var value : scope.getValue().getAsJsonArray()) {
                        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) commands.add(value.getAsString());
                    }
                    if (!commands.isEmpty()) closedTownPoints.put(scope.getKey(), commands);
                }
            }
            if (root.has("homes") && root.get("homes").isJsonObject()) {
                for (var e : root.getAsJsonObject("homes").entrySet()) {
                    Entry entry = parseEntry(e.getValue());
                    if (entry != null) homes.put(e.getKey(), entry);
                }
            }
            archive.clear();
            if (root.has("archive") && root.get("archive").isJsonObject()) {
                for (var t : root.getAsJsonObject("archive").entrySet()) {
                    if (!t.getValue().isJsonObject()) continue;
                    JsonObject rec = t.getValue().getAsJsonObject();
                    Entry ts = rec.has("ts") ? parseEntry(rec.get("ts")) : null;
                    Map<String, Entry> phomes = new LinkedHashMap<>();
                    if (rec.has("phomes") && rec.get("phomes").isJsonObject()) {
                        for (var p : rec.getAsJsonObject("phomes").entrySet()) {
                            Entry entry = parseEntry(p.getValue());
                            if (entry != null) phomes.put(p.getKey(), entry);
                        }
                    }
                    archive.put(t.getKey(), new TownRecord(ts, phomes));
                }
            }
            outbox.clear();
            if (root.has("outbox") && root.get("outbox").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("outbox")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    Pending p = new Pending();
                    p.kind = str(o, "kind");
                    p.town = str(o, "town");
                    p.name = str(o, "name");
                    p.x = dbl(o, "x");
                    p.y = dbl(o, "y");
                    p.z = dbl(o, "z");
                    p.dimension = str(o, "dimension");
                    p.at = (long) dbl(o, "at");
                    p.attempts = (int) dbl(o, "attempts");
                    if (!p.dimension.isEmpty() && p.attempts < 20) outbox.add(p);
                }
            }
            enclosureOutbox.clear();
            if (root.has("enclosureOutbox") && root.get("enclosureOutbox").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("enclosureOutbox")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    enclosureOutbox.add(new ClosedTownPoint(
                            str(o, "kind"), str(o, "name"), str(o, "pointKey"), str(o, "command"),
                            dbl(o, "x"), dbl(o, "y"), dbl(o, "z"), str(o, "dimension"),
                            (long) dbl(o, "at"), (int) dbl(o, "attempts")));
                }
            }
            dirty = false;
        } catch (Exception e) {
            System.err.println("[Oleda][town] 小镇档案读取失败(按空档案继续): " + e);
        }
    }

    /** 落盘（只在有变化时写）。 */
    public static synchronized void saveQuietly() {
        if (!dirty) return;
        var cfg = cn.oleda.find.OledaFind.config();
        if (cfg == null) return;
        try {
            Files.createDirectories(cfg.dataDirectory());
            cn.oleda.find.FindConfig.writeAtomically(cfg.dataDirectory().resolve(FILE_NAME), toJson().toString());
            dirty = false;
        } catch (IOException e) {
            System.err.println("[Oleda][town] 小镇档案写入失败: " + e.getMessage());
        }
    }

    private static JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("v", 1);
        root.addProperty("town", town);
        root.addProperty("lastWarnDate", lastWarnDate);
        JsonObject hs = new JsonObject();
        for (var e : homes.entrySet()) hs.add(e.getKey(), entryJson(e.getValue()));
        root.add("homes", hs);
        JsonObject closed = new JsonObject();
        closedHomes.forEach((scope, commands) -> {
            JsonArray items = new JsonArray();
            commands.forEach(items::add);
            closed.add(scope, items);
        });
        root.add("closedHomes", closed);
        JsonObject closedTown = new JsonObject();
        closedTownPoints.forEach((scope, commands) -> {
            JsonArray items = new JsonArray();
            commands.forEach(items::add);
            closedTown.add(scope, items);
        });
        root.add("closedTownPoints", closedTown);
        JsonObject ar = new JsonObject();
        for (var t : archive.entrySet()) {
            JsonObject rec = new JsonObject();
            if (t.getValue().ts() != null) rec.add("ts", entryJson(t.getValue().ts()));
            JsonObject ps = new JsonObject();
            for (var p : t.getValue().phomes().entrySet()) ps.add(p.getKey(), entryJson(p.getValue()));
            rec.add("phomes", ps);
            ar.add(t.getKey(), rec);
        }
        root.add("archive", ar);
        JsonArray out = new JsonArray();
        synchronized (TownPoints.class) {
            for (Pending p : outbox) {
                JsonObject o = new JsonObject();
                o.addProperty("kind", p.kind);
                o.addProperty("town", p.town);
                o.addProperty("name", p.name);
                o.addProperty("x", p.x);
                o.addProperty("y", p.y);
                o.addProperty("z", p.z);
                o.addProperty("dimension", p.dimension);
                o.addProperty("at", p.at);
                o.addProperty("attempts", p.attempts);
                out.add(o);
            }
        }
        root.add("outbox", out);
        JsonArray enclosures = new JsonArray();
        for (ClosedTownPoint item : enclosureOutbox) {
            JsonObject o = new JsonObject();
            o.addProperty("kind", item.kind());
            o.addProperty("name", item.name());
            o.addProperty("pointKey", item.pointKey());
            o.addProperty("command", item.command());
            o.addProperty("x", item.x());
            o.addProperty("y", item.y());
            o.addProperty("z", item.z());
            o.addProperty("dimension", item.dimension());
            o.addProperty("at", item.at());
            o.addProperty("attempts", item.attempts());
            enclosures.add(o);
        }
        root.add("enclosureOutbox", enclosures);
        return root;
    }

    private static JsonObject entryJson(Entry e) {
        JsonObject o = new JsonObject();
        o.addProperty("x", e.x());
        o.addProperty("y", e.y());
        o.addProperty("z", e.z());
        o.addProperty("dimension", e.dimension());
        o.addProperty("at", e.at());
        return o;
    }

    private static Entry parseEntry(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject o = el.getAsJsonObject();
        String dim = str(o, "dimension");
        if (dim.isEmpty()) return null;
        return new Entry(dbl(o, "x"), dbl(o, "y"), dbl(o, "z"), dim, (long) dbl(o, "at"));
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static double dbl(JsonObject o, String key) {
        try {
            return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsDouble() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
