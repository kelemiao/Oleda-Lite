package cn.oleda.find;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 玩家动态密钥管理 —— 全自动 enroll,玩家零配置。
 *
 * 身份链路(与服务端 PlayerKeyRegistry 对齐,20260830):
 *   1. mod 进世界发现没有密钥 → POST /v1/fast-arrivals/enroll {player};
 *   2. 服务端校验玩家在线后,由 bot 游戏内私聊发 8 位绑定码(10 分钟有效);
 *   3. 本类从聊天流自动抓码(Client.onGameMessage → onChatMessage),玩家无感;
 *   4. 用 wrapToken(=SHA-256("xfind-enroll-wrap-v1|"+CODE) base64url) 封装
 *      confirm 请求 → 服务端签发 per-player key,应答也用 wrapToken 封装
 *      (嗅探者拿不到码,既伪造不了请求也解不开应答);
 *   5. key 落盘前用每个安装独立生成的随机 device.key 做 AES-256-GCM 封装；
 *      只拷走 settings.json 无法解出长期密钥。device.key 缺失或损坏一律拒绝
 *      旧 blob 并重新 enroll，绝不退回公开 UUID 派生密钥。
 *
 * 玩家不可见、不可改:配置界面的令牌输入框已移除,重绑 = 服务端吊销后本类自动重走。
 */
public final class FastArrivalKeyManager {
    /** 与服务端 CODE_ALPHABET 对齐(去掉易混字符),从私聊文案里抓 8 位码。 */
    private static final Pattern CODE_PATTERN = Pattern.compile("正在注册服务器\\s*([A-HJ-NP-Z2-9]{8})");
    private static final String WRAP_DOMAIN = "xfind-enroll-wrap-v1|";
    private static final long ENROLL_RETRY_MS = 20_000L;
    /** 指数退避上限:1<<5=32 倍 ≈ 640s,必须大于服务端 IP 限频窗(20 次/10 分钟,且被拒的请求也计数)。
     *  固定 20s 节奏在故障期会自行打满配额,而每次重试又把滑动窗口续满,一旦打满即永久 429。 */
    private static final int ENROLL_RETRY_MAX_SHIFT = 5;
    private static final long ENROLL_HTTP_TIMEOUT_MS = 10_000L;
    /** enroll 返回 200 后等游戏内绑定码私聊的最长时间;超时视同私聊没送到,按退避回退重试。 */
    private static final long ENROLL_AWAIT_CODE_MS = 45_000L;
    private static final AtomicBoolean ENROLL_HTTP_INFLIGHT = new AtomicBoolean(false);
    private static final AtomicBoolean INVALIDATING = new AtomicBoolean(false);

    private static volatile String kid;
    private static volatile String key;
    private static volatile String ownerUuid;
    private static volatile String ownerName;
    private static volatile boolean enrolling;
    /** 下次允许发起 enroll 的时刻(指数退避),0=随时可试。 */
    private static volatile long nextEnrollAllowedAt;
    /** enroll 连续失败次数,决定退避倍数;成功或 invalidate 清零。 */
    private static final java.util.concurrent.atomic.AtomicInteger enrollFailures = new java.util.concurrent.atomic.AtomicInteger();
    /** 本次 enroll 会话的玩家名与 wrap token(抓到码后生成,confirm 用完即弃)。 */
    private static volatile String enrollPlayer;
    private static volatile String enrollUuid;
    private static volatile String wrapToken;
    /** 已收到 enroll 200、正在等绑定码私聊的截止时刻(ms);0 = 不在等。 */
    private static volatile long awaitCodeDeadlineAt;
    private static final java.util.concurrent.atomic.AtomicLong ENROLL_GENERATION =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile long enrollGeneration;
    private static volatile boolean configLoadedOnce;
    /** Human-readable enrollment phase used by the initialization HUD. */
    private static volatile String enrollPhase = "等待申请服务器注册";

    private FastArrivalKeyManager() {
    }

    public static String currentKey() {
        return key;
    }

    public static String currentKid() {
        return kid;
    }

    public static boolean isReady() {
        if (key == null || kid == null || key.isBlank() || kid.isBlank()) return false;
        String currentUuid = playerUuidOrNull();
        return currentUuid == null || FastArrivalEnrollmentGuard.keyBelongsTo(ownerUuid, currentUuid);
    }

    public static String initializationFailure() {
        return !isReady() && enrollFailures.get() > 0 ? "服务器注册未成功，按退避间隔自动重试" : "";
    }

    /**
     * Dynamic, non-blocking registration status for the existing right-top HUD.
     * This only formats local state; the retry cadence and API traffic are unchanged.
     */
    public static String initializationStatus() {
        if (isReady()) return "注册与会话已校验";
        if (enrolling) return enrollPhase;
        long remaining = nextEnrollAllowedAt - System.currentTimeMillis();
        if (remaining > 0L) {
            return "注册限流 · " + ((remaining + 999L) / 1000L) + " 秒后自动重试";
        }
        return enrollPhase;
    }

    public static void retryInitialization() {
        if (isReady() || ENROLL_HTTP_INFLIGHT.get()) return;
        // 卡在「已申请注册 · 等待服务器私聊校验」(绑定码一直没到):放弃本次申请,下一 tick 立即重新申请。
        // confirm 在途(码已抓到)时只清零退避,不打断它。
        if (enrolling && wrapToken == null) resetEnroll();
        nextEnrollAllowedAt = 0L;
    }

    /**
     * 退出世界/服务器:丢掉还没拿到绑定码的等待状态,下次进世界重新申请。
     * 已经抓到码、confirm 在途的让它自己完成(密钥属于账号,回来仍有效)。
     */
    public static void onWorldLeft() {
        if (isReady() || wrapToken != null) return;
        if (enrolling || awaitCodeDeadlineAt > 0L) {
            ENROLL_GENERATION.incrementAndGet();
            enrollGeneration = ENROLL_GENERATION.get();
            resetEnroll();
        }
    }

    public static boolean isEnrollWhisper(String text) {
        return text != null && CODE_PATTERN.matcher(text).find();
    }

    /** 清除内存与落盘的密钥,随后 tick 自动重新 enroll。两个调用方:服务端对 kid 鉴权失败
     *  (401 bad_key/bad_signature);设置界面「重新注册本机密钥」按钮(换机/排障)。 */
    public static void invalidate() {
        if (!INVALIDATING.compareAndSet(false, true)) return;
        try {
            FindConfig config = OledaFind.config();
            boolean hadLiveSession;
            synchronized (FastArrivalKeyManager.class) {
                hadLiveSession = key != null || kid != null || ownerUuid != null
                        || config != null && (config.fastArrivalKid != null && !config.fastArrivalKid.isBlank()
                        || config.fastArrivalKeyEnc != null && !config.fastArrivalKeyEnc.isBlank());
                if (!hadLiveSession) return;
                // Invalidate every callback before touching shared state. HTTP workers may
                // already have a successful response queued for the main thread.
                ENROLL_GENERATION.incrementAndGet();
                key = null;
                kid = null;
                ownerUuid = null;
                ownerName = null;
                wrapToken = null;
                enrollUuid = null;
                enrollPlayer = null;
                enrolling = false;
                awaitCodeDeadlineAt = 0L;
                enrollGeneration = ENROLL_GENERATION.get();
                configLoadedOnce = false;
                enrollFailures.set(0);
                nextEnrollAllowedAt = 0L;
                enrollPhase = "等待申请服务器注册";
            }
            cn.oleda.find.secure.SecureSession.clear("身份密钥已失效");
            if (config != null) {
                // 配置的清空和落盘只放在主线程:调用方多在网络应答线程里。
                Runnable clearSavedKey = () -> {
                    config.fastArrivalKid = "";
                    config.fastArrivalKeyEnc = "";
                    config.fastArrivalKeyOwnerUuid = "";
                    config.fastArrivalKeyOwnerName = "";
                    config.save();
                };
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc == null || mc.isSameThread()) {
                    clearSavedKey.run();
                } else {
                    try {
                        mc.execute(clearSavedKey);
                    } catch (java.util.concurrent.RejectedExecutionException ignored) {
                        clearSavedKey.run();   // 游戏正在退出:宁可就地写,也别把旧密钥留在盘上
                    }
                }
            }
            System.out.println("[FastArrivalKeyManager] 密钥已清除(服务端拒绝或设置页手动重置),稍后自动重新绑定");
        } finally {
            INVALIDATING.set(false);
        }
    }

    /**
     * tick 驱动(仅在游戏内、玩家存在时调用):加载配置里的加密密钥,没有就自动 enroll。
     * 全流程无玩家交互;失败按指数退避重试。
     */
    public static void ensureEnrolled(net.minecraft.client.Minecraft mc) {
        if (mc == null || mc.player == null) return;
        FindConfig config = OledaFind.config();
        // 开启 bot 服务 或 本地飞行(beta)任一都要身份:会话取参数/数据密钥的凭证。
        // (纯本地模式 2026-09-19 起同样 enroll;不再"不连 API"。)
        if (config == null || (!config.fastArrivalEnabled && !config.fastArrivalLocalRun)) return;
        String currentUuid = playerUuidOrNull();
        if (key != null && !FastArrivalEnrollmentGuard.keyBelongsTo(ownerUuid, currentUuid)) {
            // A profile switch inside one JVM must never reuse the previous
            // account's long-lived key or let its in-flight response land.
            invalidate();
            config = OledaFind.config();
            if (config == null || (!config.fastArrivalEnabled && !config.fastArrivalLocalRun)) return;
        }
        if (!configLoadedOnce) {
            configLoadedOnce = true;
            tryLoadFromStorage(mc, config);
        }
        expireAwaitingCode(System.currentTimeMillis());
        if (isReady() || enrolling) return;
        if (System.currentTimeMillis() < nextEnrollAllowedAt) return;
        startEnroll(config, mc.player.getName().getString(), currentUuid);
    }

    /** 聊天钩子:Client.onGameMessage 每条游戏消息都进来,抓到绑定码就走 confirm。 */
    public static void onChatMessage(String text) {
        // 0902 实录:码 99S4N2CB 到达聊天栏但 mod 未 confirm,服务端无第二次签发、客户端 confirm 日志 0 条。
        // 根因是 enrolling 门控与状态时序竞态:HTTP 超时回调 resetEnroll / 会话期 isReady 翻转,
        // 都会让已送达的码被这行 return 静默丢弃,玩家永远卡"正在绑定动态密钥"。
        // 修复:isReady 时才忽略聊天码;未就绪就一律尝试抓码。confirm 本身幂等
        // (服务端无挂起挑战时报 no_pending_challenge,不会误签),重复码无副作用。
        if (text == null || isReady()) return;
        if (wrapToken != null) return;
        Matcher m = CODE_PATTERN.matcher(text);
        if (!m.find()) return;
        String code = m.group(1);
        String player = enrollPlayer;
        String uuid = enrollUuid;
        if (player == null || player.isBlank() || uuid == null || uuid.isBlank()) {
            // 会话状态丢失(enroll 超时/竞态 reset)但码已送达:用本地玩家名补齐再 confirm。
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            player = mc != null && mc.player != null ? mc.player.getName().getString() : null;
            uuid = playerUuidOrNull();
            if (player == null || player.isBlank() || uuid == null || uuid.isBlank()) return;
            enrollPlayer = player;
            enrollUuid = uuid;
            enrollGeneration = ENROLL_GENERATION.incrementAndGet();
            enrolling = true;
        }
        String currentPlayer = currentPlayerName();
        String currentUuid = playerUuidOrNull();
        if (!player.equalsIgnoreCase(currentPlayer)
                || !FastArrivalEnrollmentGuard.keyBelongsTo(uuid, currentUuid)) {
            resetEnroll();
            return;
        }
        System.out.println("[FastArrivalKeyManager] 抓到绑定码,提交 confirm (enrolling=" + enrolling + ")");
        try {
            String token = sha256Url(WRAP_DOMAIN + code.toUpperCase());
            long generation = enrollGeneration;
            wrapToken = token;
            awaitCodeDeadlineAt = 0L;
            enrollPhase = "正在确认本机密钥";
            JsonObject plain = new JsonObject();
            plain.addProperty("player", player);
            JsonObject env = FastArrivalCrypto.seal(plain, token, "POST /v1/fast-arrivals/enroll/confirm");
            JsonObject body = new JsonObject();
            body.addProperty("player", player);
            body.add("env", env);
            sendConfirm(body, player, uuid, token, generation);
        } catch (Exception e) {
            System.out.println("[FastArrivalKeyManager] confirm 构造失败: " + e);
            resetEnroll();
        }
    }

    // ── 内部实现 ──────────────────────────────────────────────────────────

    private static void startEnroll(FindConfig config, String player, String uuid) {
        if (!ENROLL_HTTP_INFLIGHT.compareAndSet(false, true)) return;
        long generation = ENROLL_GENERATION.incrementAndGet();
        synchronized (FastArrivalKeyManager.class) {
            enrolling = true;
            enrollPhase = "正在申请服务器注册";
            enrollPlayer = player;
            enrollUuid = uuid;
            enrollGeneration = generation;
            awaitCodeDeadlineAt = 0L;
        }
        JsonObject body = new JsonObject();
        body.addProperty("player", player);
        try {
            // 走 ApiHttp:直连,失败自动换 HTTP/1.1 新连接重试一次(与其它接口一致)
            cn.oleda.find.ApiHttp.postJson(config.fastArrivalApiUrl + "/v1/fast-arrivals/enroll",
                    body.toString(), "enroll", Duration.ofMillis(ENROLL_HTTP_TIMEOUT_MS),
                    (status, responseBody) -> handleEnrollResponse(generation, status));
        } catch (RuntimeException e) {
            System.out.println("[FastArrivalKeyManager] enroll 提交异常: " + e);
            if (ENROLL_HTTP_INFLIGHT.get()) handleEnrollResponse(generation, -1);
        }
    }

    private static void handleEnrollResponse(long generation, int status) {
        ENROLL_HTTP_INFLIGHT.set(false);
        if (generation != enrollGeneration) return;
        if (status != 200) {
            // 服务端未开启 enroll / 玩家不在线 / 无可用 bot / 429 限频:指数退避后由 tick 再试
            long wait = scheduleRetry();
            System.out.println("[FastArrivalKeyManager] enroll 申请失败(status="
                    + status + ")," + (wait / 1000) + "s 后重试");
            enrollPhase = "注册限流 · " + (wait / 1000) + " 秒后自动重试";
            resetEnroll();
            return;
        }
        // 申请成功:等游戏内私聊送码,onChatMessage 接力;超时没等到由 expireAwaitingCode 回退重试
        synchronized (FastArrivalKeyManager.class) {
            if (generation != enrollGeneration) return;
            if (wrapToken != null) return; // 码已先到、confirm 已在途:别覆盖它的状态
            awaitCodeDeadlineAt = System.currentTimeMillis() + ENROLL_AWAIT_CODE_MS;
            enrolling = true;
        }
        enrollPhase = "已申请注册 · 等待服务器私聊校验";
        System.out.println("[FastArrivalKeyManager] 绑定码已申请,等待游戏内私聊…");
    }

    private static void sendConfirm(JsonObject body, String player, String expectedUuid,
            String token, long generation) {
        FindConfig config = OledaFind.config();
        String base = config == null || config.fastArrivalApiUrl == null
                ? "" : config.fastArrivalApiUrl.trim();
        try {
            // 走 ApiHttp:直连,失败自动换 HTTP/1.1 新连接重试一次(与其它接口一致)
            cn.oleda.find.ApiHttp.postJson(base + "/v1/fast-arrivals/enroll/confirm",
                    body.toString(), "enroll/confirm", Duration.ofMillis(ENROLL_HTTP_TIMEOUT_MS),
                    (status, responseBody) -> handleConfirmResponse(status, responseBody,
                            player, expectedUuid, token, generation));
        } catch (RuntimeException e) {
            System.out.println("[FastArrivalKeyManager] confirm 提交异常: " + e);
            handleConfirmResponse(-1, "", player, expectedUuid, token, generation);
        }
    }

    private static void handleConfirmResponse(int status, String responseBody, String player,
            String expectedUuid, String token, long generation) {
        if (generation != enrollGeneration) {
            System.out.println("[FastArrivalKeyManager] 丢弃已失效的 confirm 回调");
            return;
        }
        if (status != 200) {
            System.out.println("[FastArrivalKeyManager] confirm 失败: "
                    + (status < 0 ? "网络异常(status=" + status + ")" : String.valueOf(status)));
            scheduleRetry();
            resetEnroll();
            return;
        }
        try {
            JsonObject envelope = JsonParser.parseString(responseBody).getAsJsonObject();
            JsonObject json = FastArrivalCrypto.open(envelope, token, "resp");
            String newKid = json.has("kid") ? json.get("kid").getAsString() : null;
            String newKey = json.has("key") ? json.get("key").getAsString() : null;
            if (newKid == null || newKey == null || newKid.isBlank() || newKey.isBlank()) {
                throw new IllegalArgumentException("confirm 响应缺少 kid/key");
            }
            // 此回调跑在 HttpClient 线程:store() 会写 config 字段并落盘,必须切回主线程,
            // 否则与主线程的设置界面保存 / localflight 读取构成数据竞争
            String kidF = newKid, keyF = newKey, expectedName = player;
            net.minecraft.client.Minecraft.getInstance().execute(() -> {
                if (!FastArrivalEnrollmentGuard.acceptsResponse(generation, enrollGeneration,
                        expectedUuid, playerUuidOrNull(), expectedName, currentPlayerName())) {
                    System.out.println("[FastArrivalKeyManager] 丢弃跨账号或跨代际 confirm 响应");
                    return;
                }
                try {
                    synchronized (FastArrivalKeyManager.class) {
                        store(OledaFind.config(), kidF, keyF, expectedUuid, expectedName);
                        kid = kidF;
                        key = keyF;
                        ownerUuid = expectedUuid;
                        ownerName = expectedName;
                        enrollFailures.set(0);
                        nextEnrollAllowedAt = 0L;
                        enrollGeneration = ENROLL_GENERATION.incrementAndGet();
                        resetEnroll();
                        enrollPhase = "注册与会话已校验";
                    }
                    cn.oleda.find.secure.SecureSession.onKeyReady();
                    System.out.println("[FastArrivalKeyManager] 动态密钥绑定成功 kid=" + kidF);
                } catch (RuntimeException storeFailure) {
                    scheduleRetry();
                    resetEnroll();
                    System.out.println("[FastArrivalKeyManager] 密钥提交主线程失败: " + storeFailure);
                }
            });
        } catch (Exception e) {
            System.out.println("[FastArrivalKeyManager] confirm 应答解析失败: " + e);
            scheduleRetry();
            resetEnroll();
        }
    }

    private static void resetEnroll() {
        enrolling = false;
        wrapToken = null;
        enrollPlayer = null;
        enrollUuid = null;
        awaitCodeDeadlineAt = 0L;
    }

    /**
     * 等绑定码私聊超时(私聊没送到 / 被拦):放弃本次申请,按退避回退重试。
     * 只在主线程 tick(ensureEnrolled)调用;返回 true 表示本次确实超时回退。
     */
    static boolean expireAwaitingCode(long now) {
        if (!enrolling || isReady()) return false;
        synchronized (FastArrivalKeyManager.class) {
            if (!enrolling || awaitCodeDeadlineAt <= 0L || now < awaitCodeDeadlineAt) return false;
            resetEnroll();
            long wait = scheduleRetry(now);
            enrollPhase = "等待私聊超时 · " + ((wait + 999L) / 1000L) + " 秒后自动重试";
            System.out.println("[FastArrivalKeyManager] 等待绑定码私聊超时("
                    + (ENROLL_AWAIT_CODE_MS / 1000) + "s),放弃本次申请并回退重试(" + (wait / 1000) + "s 后)");
            return true;
        }
    }

    /** 记一次失败并按指数退避安排下次尝试,返回本次等待毫秒数。 */
    private static long scheduleRetry() {
        return scheduleRetry(System.currentTimeMillis());
    }

    private static long scheduleRetry(long now) {
        long wait = ENROLL_RETRY_MS << Math.min(enrollFailures.get(), ENROLL_RETRY_MAX_SHIFT);
        enrollFailures.incrementAndGet();
        nextEnrollAllowedAt = now + wait;
        return wait;
    }

    private static void tryLoadFromStorage(net.minecraft.client.Minecraft mc, FindConfig config) {
        String blob = config.fastArrivalKeyEnc;
        String storedKid = config.fastArrivalKid;
        if (blob == null || blob.isBlank() || storedKid == null || storedKid.isBlank()) return;
        String currentUuid = playerUuidOrNull();
        String currentName = currentPlayerName();
        if (!FastArrivalEnrollmentGuard.keyBelongsTo(config.fastArrivalKeyOwnerUuid, currentUuid)) {
            clearStoredKey(config);
            System.out.println("[FastArrivalKeyManager] 本地密钥不属于当前账号,将重新绑定");
            return;
        }
        try {
            String plain;
            if (blob.startsWith("v2:")) {
                plain = DeviceKeyStore.openExisting(deviceStateDir(), blob);
            } else {
                clearStoredKey(config);
                System.out.println("[FastArrivalKeyManager] 旧格式密钥缺少账号所有权,将重新绑定");
                return;
            }
            if (plain == null || plain.isBlank()) return;
            kid = storedKid;
            key = plain;
            ownerUuid = currentUuid;
            ownerName = config.fastArrivalKeyOwnerName;
            if (ownerName == null || ownerName.isBlank()) ownerName = currentName;
            enrollPhase = "注册与会话已校验";
            cn.oleda.find.secure.SecureSession.onKeyReady();
        } catch (Exception e) {
            // 换账号/UUID 变化/数据损坏:丢弃本地 blob,走重新 enroll
            clearStoredKey(config);
            System.out.println("[FastArrivalKeyManager] 本地密钥解密失败,将重新绑定: " + e);
        }
    }

    private static void store(FindConfig config, String newKid, String newKey,
            String uuid, String playerName) {
        if (config == null) return;
        try {
            String sealed = DeviceKeyStore.seal(newKey,
                    DeviceKeyStore.loadOrCreate(deviceStateDir()));
            config.fastArrivalKid = newKid;
            config.fastArrivalKeyEnc = sealed;
            config.fastArrivalKeyOwnerUuid = uuid;
            config.fastArrivalKeyOwnerName = playerName == null ? "" : playerName;
            config.save();
        } catch (Exception e) {
            config.fastArrivalKid = "";
            config.fastArrivalKeyEnc = "";
            config.fastArrivalKeyOwnerUuid = "";
            config.fastArrivalKeyOwnerName = "";
            config.save();
            System.out.println("[FastArrivalKeyManager] 密钥落盘失败(仅本次会话可用): " + e);
        }
    }

    private static Path deviceStateDir() {
        return FabricLoader.getInstance().getConfigDir().resolve("oleda");
    }

    private static String playerUuidOrNull() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        return mc != null && mc.player != null ? mc.player.getUUID().toString() : null;
    }

    private static String currentPlayerName() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        return mc != null && mc.player != null ? mc.player.getName().getString() : null;
    }

    private static void clearStoredKey(FindConfig config) {
        if (config == null) return;
        config.fastArrivalKid = "";
        config.fastArrivalKeyEnc = "";
        config.fastArrivalKeyOwnerUuid = "";
        config.fastArrivalKeyOwnerName = "";
        config.save();
    }

    private static String sha256Url(String input) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(h);
    }
}
