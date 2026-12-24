package cn.oleda.find.secure;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.ArrayList;
import java.util.Locale;
import cn.oleda.find.resources.ReleaseDelta;
import java.util.concurrent.atomic.AtomicBoolean;

import com.google.gson.JsonObject;
import cn.oleda.find.town.TownDetect;
import cn.oleda.find.town.TownPoints;
import com.google.gson.JsonParser;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.fabricmc.loader.api.FabricLoader;

import cn.oleda.find.FastArrivalCrypto;
import cn.oleda.find.FastArrivalKeyManager;
import cn.oleda.find.FindConfig;
import cn.oleda.find.OledaFind;
import cn.oleda.find.Waypoints;
import cn.oleda.find.localflight.FlightParams;

/**
 * Signed server identity, data-key and lease session. Flight control is local:
 * {@link FlightParams#current()} always has a complete built-in configuration.
 * A signed session may additionally provide a partial params object; omitted
 * fields retain local defaults. Missing params never prevents data access.
 *
 * The authenticated envelope binds kid to the player; Ed25519 verifies the
 * response. Data keys reside in memory and are cleared on disconnect. Two-stage
 * session/claim negotiation and online-player verification protect data access,
 * independently of optional flight tuning. Single-player sends no session calls.
 */
public final class SecureSession {

    /** 公钥资源:base64(X.509 SubjectPublicKeyInfo)。只信任 jar 内构建产物；缺失即拒绝对话。 */
    private static final String PUBKEY_RESOURCE = "/assets/oleda/session_pub.txt";
    private static final String SIG_DOMAIN = "oleda-session-v1|";
    /** 构建形态标记:防篡改挑战按「版本#flavor」登记清单——混淆版类名不同,与明文版分开登记。
     *  发布线(release/1.21.11-obf-nophigros)构建时本常量改为 "obf"(该线唯一的一行差异)。 */
    private static final String FLAVOR = "plain-mc26.3";
    private static final long HTTP_TIMEOUT_MS = 15_000L;
    private static final long REFRESH_MARGIN_MS = 5 * 60_000L;
    private static final long RETRY_MIN_MS = 60_000L;
    private static final long RETRY_MAX_MS = 10 * 60_000L;
    /** Bot presence can lag the join by a few seconds; do not sit in the 60s deny backoff. */
    private static final long PRESENCE_RETRY_MS = 2_000L;
    /** Poll at the server's minimum claim cadence; movement evidence has only a three-second window. */
    private static final long CLAIM_INTERVAL_MS = 1_000L;
    private static final long CLAIM_MIN_INTERVAL_MS = 1_000L;
    private static final long PRESENCE_INTERVAL_MS = 30_000L;
    /** Waypoint package responses may be delayed while the server assembles a large zip. */
    private static final long WAYPOINT_RESPONSE_MAX_AGE_MS = 10 * 60_000L;
    /** Keep the connection open while the server assembles the waypoint archive. */
    private static final long WAYPOINT_HTTP_TIMEOUT_MS = 5 * 60_000L;

    private static final AtomicBoolean INFLIGHT = new AtomicBoolean(false);
    private static final Base64.Decoder B64 = Base64.getDecoder();
    private static final Base64.Decoder B64URL = Base64.getUrlDecoder();

    /** 会话密钥(仅内存;退出服务器时清零)。volatile 引用 + 数组内容只在本类内替换。 */
    private static volatile byte[] dataKey;
    private static volatile int dataKeyVer;
    /** Per-release updater key delivered inside the authenticated claim envelope. */
    private static volatile byte[] releaseKey;
    private static volatile String releaseKeyVersion = "";
    private static volatile String releaseKeyDigest = "";
    private static volatile ReleaseDelta releaseDelta;
    /** Opaque authorization attempt id. It contains no resource decryption material. */
    private static volatile String sessionId;
    private static volatile long nextPresenceAt;
    /** Waiting for server-side movement and view confirmation. */
    private static volatile boolean armed;
    /** 本次武装的时刻(ms;0 = 未武装):用来判断「等授权」等了多久,见 authorizationStatus。 */
    private static volatile long armedAtMs;
    /** 下一次 claim 尝试时刻(armed 期间每 CLAIM_INTERVAL_MS 一次)。 */
    private static volatile long nextClaimAt;
    private static volatile long lastClaimAt;
    private static volatile long lastClaimStarted;
    private record VerifyConfirmation(int generation, long receivedAt) {}
    private static volatile VerifyConfirmation verifyConfirmation;
    /** 会话代际:clear() 递增;在途应答回来时若代际不符则整包丢弃(退出世界后不得复活状态)。 */
    private static volatile int sessionEpoch;
    /** bot 账号名单:随密钥包**加密下发**(不硬编码——防静态破解、改名只改服务器)。仅内存。 */
    private static volatile String[] verifyBotNames = new String[0];
    private static final ClientConnectionSignals CONNECTION_SIGNALS = new ClientConnectionSignals();
    private record PendingTaskHint(String sender, String player, String uuid, long until) {}
    private static volatile PendingTaskHint pendingTaskHint;
    /** 本次会话的首次校验回传是否已打日志(每次回传都打会刷屏;只打第一条)。 */
    private static volatile boolean verifyEchoLogged;
    /** 回传节流:最近一次回传时刻与码(同码去重/最小间隔)。 */
    private static volatile long lastEchoAt;
    private static volatile String lastEchoCode = "";
    /** 租约截止(ms);0=无会话。 */
    private static volatile long leaseUntil;
    private static volatile boolean wasInWorld;
    private static volatile long nextAttemptAt;
    private static volatile long retryDelayMs = RETRY_MIN_MS;
    private static volatile boolean loggedActive;
    /** 进服后「服务器校验」提示的计时(2026-12-19):只在满 60 秒仍未授权时提示一次;见 SessionNoticePolicy。 */
    private static final SessionNoticePolicy AUTHORIZATION_NOTICES = new SessionNoticePolicy();
    private static volatile String lastDenyReason = "";

    // ── 点位包同步状态(每会话一次)──────────────────────────────────────────
    /** 本次会话是否已成功拿到点位包(clear() 复位)。 */
    private static volatile boolean waypointsDone;
    private static volatile long waypointsRefreshAt;
    /** 本次会话是否已真正装载过(成功路径专用;供租约续期判断「该不该再给机会」)。 */
    private static volatile boolean waypointsApplied;
    /** 本会话已尝试次数(指数退避,租约有效期间继续重试)。 */
    private static volatile int waypointsAttempts;
    /** 下一次点位包重试时刻。 */
    private static volatile long waypointsNextTryAt;
    private static final AtomicBoolean WPTS_INFLIGHT = new AtomicBoolean(false);
    private static final long WPTS_RETRY_MS = 30_000L;
    private static final long WPTS_RETRY_MAX_MS = 5 * 60_000L;

    // ── 小镇传送点同步状态(每会话一次,2026-09-24)────────────────────────────
    /** 本次会话是否已成功同步小镇数据。 */
    private static volatile boolean townDone;
    private static volatile boolean townApplied;
    private static volatile String initializationMetadataFailure = "";
    private static volatile String initializationTownsFailure = "";
    /** 本会话已尝试次数(3 次不成就放弃)。 */
    private static volatile int townAttempts;
    /** 下一次重试时刻。 */
    private static volatile long townNextTryAt;
    private static final AtomicBoolean TOWN_INFLIGHT = new AtomicBoolean(false);
    private static final long TOWN_RETRY_MS = 30_000L;
    /** Never enabled in production: only the isolated server-auth harness sets this JVM flag. */
    private static final String TEST_SERVER_AUTH_HARNESS_PROPERTY = "oleda.test.serverAuthHarness";
    /** 本会话是否已按识别出的小镇补取过一次档案(带 town 的第二次 sync)。 */
    private static volatile boolean townArchiveFetched;
    /** 上一次同步所用的小镇(手动配置改动后据此重新同步)。 */
    private static volatile String townLastSyncTown = "";

    /** Ed25519 公钥:null=未加载;-1=已尝试且不可用(资源缺失/解析失败)。 */
    private static volatile Object publicKeyState;

    private SecureSession() {
    }

    /** 主线程 tick(OledaFind END_CLIENT_TICK):取参调度 + 退出销毁。 */
    public static void tick(Minecraft mc) {
        boolean inWorld = mc != null && mc.player != null && mc.level != null;
        if (!inWorld) {
            onDisconnect();
            return;
        }
        wasInWorld = true;
        CONNECTION_SIGNALS.expire(System.currentTimeMillis());
        PendingTaskHint hint = pendingTaskHint;
        if (hint != null && System.currentTimeMillis() >= hint.until()) pendingTaskHint = null;
        FindConfig config = OledaFind.config();
        if (config == null) {
            return;
        }
        // 开启 bot 服务 或 本地飞行(beta)任一,都需要会话取参/取密钥——
        // 本地模式不许绕门控(2026-09-19 设计),只是不下单给 bot。
        // (normalizeFastArrival 保证两者至少开一个;都关时这里自然不联网。)
        if (!config.fastArrivalEnabled && !config.fastArrivalLocalRun) {
            return;
        }
        if (!sessionEnvironmentAllowed(
                mc.hasSingleplayerServer(), Boolean.getBoolean(TEST_SERVER_AUTH_HARNESS_PROPERTY))) {
            return; // 单机:服务端在线校验必然不过,不发请求
        }
        // 2026-12-19 主人:「只有在超过60s未成功授权弹出授权失败提示」。进服后一直没拿到授权、满 60 秒才提示
        // 一次(这次连接里不再重复);平时授权一两秒就到,什么都不弹。
        long noticeNow = System.currentTimeMillis();
        if (!isRegistered() && AUTHORIZATION_NOTICES.failureDue(noticeNow)) {
            cn.oleda.find.OverlayNotice.warning("未完成服务器校验",
                    "结构索引与中转不可用，本地飞行不受影响 · /xfind 重试");
        }
        // enroll 主要由 FastArrivalClient.tick 驱动;但纯本地模式(bot 服务关)那条链不走,
        // 这里兜底驱动一次——ensureEnrolled 内部有退避与幂等,每 tick 调用无副作用。
        FastArrivalKeyManager.ensureEnrolled(mc);
        if (!FastArrivalKeyManager.isReady()) {
            return; // 没身份就没有会话
        }
        SessionObservations.capture(mc.player.getYRot(), mc.player.getXRot());
        sendPendingClientDetection(config, mc);
        if (hint != null && pendingTaskHint == hint && verifyBotNames.length > 0) {
            pendingTaskHint = null;
            if (hint.player().equals(mc.player.getName().getString())
                    && hint.uuid().equals(mc.player.getUUID().toString())
                    && ClientConnectionSignals.knownSender(hint.sender(), verifyBotNames)) {
                cn.oleda.find.FastArrivalClient.onServerTaskHint();
            }
        }
        if (presenceDue(System.currentTimeMillis())) {
            presenceAsync(config, mc.player.getName().getString());
        }
        // 点位包同步(2026-09-21):进服武装后自动请求一次(带本地版本)。
        // Only an authorized session can synchronize protected resources.
        if (hasSession() && (!waypointsDone || System.currentTimeMillis() >= waypointsRefreshAt)) {
            maybeFetchWaypoints(config, mc.player.getName().getString());
        }
        // 小镇传送点同步(2026-09-24):进服武装/租约有效后请求一次 —— 小镇名单 / bot 点位 /
        // 在线 bot 快照 / 自己的 home 记录;拿到后做小镇识别、每日「数据可能不完整」提示、
        // 补传积压上报。与点位包各走各的重试节奏,互不等待。
        if (townDone
                && !cn.oleda.find.town.TownPoints.town().equals(townLastSyncTown)) {
            // 小镇归属变了(手动填/识别更新):档案要重新取一遍,重试次数也从头算
            townDone = false;
            townArchiveFetched = false;
            townNextTryAt = 0L;
            townAttempts = 0;
        }
        if (!townDone && hasSession()) {
            maybeFetchTownPoints(config, mc.player);
        }
        if (armed) {
            // A verified echo wakes the next claim without losing a signal received during a request.
            var confirmation = verifyConfirmation;
            boolean confirmed = confirmation != null && confirmation.generation() == sessionEpoch
                    && confirmation.receivedAt() > lastClaimStarted;
            long earliest = lastClaimAt + CLAIM_MIN_INTERVAL_MS;
            if (System.currentTimeMillis() >= (confirmed ? earliest : Math.max(nextClaimAt, earliest))) {
                claimAsync(config, mc.player.getName().getString());
            }
            return;
        }
        if (hasFreshSession() || System.currentTimeMillis() < nextAttemptAt) {
            return;
        }
        fetchAsync(config, mc.player.getName().getString());
    }

    public static void onDisconnect() {
        if (!wasInWorld) return;
        wasInWorld = false;
        FastArrivalKeyManager.onWorldLeft();
        clear("已退出世界/服务器");
    }

    static boolean sessionEnvironmentAllowed(boolean singleplayer, boolean testHarnessEnabled) {
        return !singleplayer || testHarnessEnabled;
    }

    /** 会话是否活跃(有密钥且未过期)。 */
    public static int resourceConnection() { return sessionEpoch; }

    public static boolean hasSession() {
        byte[] k = dataKey;
        return k != null && System.currentTimeMillis() < leaseUntil;
    }

    /**
     * 等待服务器授权时给状态卡片的文字。服务端 2026-12-13 起只认机器人私聊验证(见 onVerifyWhisper:
     * bot 私信一枚码,这里原样回传,通过即授权),不再要求移动和视角证据,通常一两秒就到,所以先只说
     * 「正在等待」;等了很久还没到(那条私信没送到或被屏蔽)才说明在等私聊验证。
     */
    public static String authorizationStatus() {
        return AuthorizationHint.waiting(armedAtMs, System.currentTimeMillis());
    }

    /** 授权前就下单时的失败提示(同上,分「稍等」和「等私聊验证」两种)。 */
    public static String authorizationRejected() {
        return AuthorizationHint.rejected(armedAtMs, System.currentTimeMillis());
    }

    /** 「服务器授权失败」提示的内容:能拿到的具体原因(注册退避、服务器拒绝)优先,否则说明还在等机器人私聊验证。 */
    static String authorizationFailureText(long nowMs) {
        String reason = cn.oleda.find.FastArrivalKeyManager.initializationFailure();
        if (reason == null || reason.isEmpty()) reason = lastDenyReason;
        boolean known = reason != null && !reason.isEmpty();
        return "进服超过 60 秒仍未通过授权 · "
                + (known ? reason : AuthorizationHint.waiting(armedAtMs, nowMs)) + " · 可输入 /xfind 重试";
    }

    /** Current connection has passed server registration; a cached identity alone is insufficient. */
    public static boolean isRegistered() {
        return System.currentTimeMillis() < leaseUntil;
    }

    /** Success is published only after signed metadata and local resource preparation finish. */
    public static boolean initializationMetadataReady() {
        return isRegistered() && waypointsApplied && Waypoints.isLoaded();
    }
    public static boolean initializationTownsReady() { return isRegistered() && townApplied; }
    public static String initializationMetadataFailure() { return initializationMetadataFailure; }
    public static String initializationTownsFailure() { return initializationTownsFailure; }

    /** Retry the failed preparations without discarding a good identity or active session. */
    public static void retryInitialization() {
        if (!isRegistered()) { nextAttemptAt = 0L; lastDenyReason = ""; }
        if (!waypointsApplied) {
            waypointsDone = false;
            waypointsNextTryAt = 0L;
            initializationMetadataFailure = "";
        }
        if (!townApplied) {
            townDone = false;
            townAttempts = 0;
            townNextTryAt = 0L;
            initializationTownsFailure = "";
        }
    }

    private static boolean hasFreshSession() {
        // 只看租约,不看数据密钥是否存在:服务端 data-key.json 缺失时载荷仍带租约,
        // 若这里要求密钥会判"不新鲜"→ 每几秒重跑两段式热循环(评审 2026-09-19)。
        return System.currentTimeMillis() < leaseUntil - REFRESH_MARGIN_MS;
    }

    /** 数据密钥(仅内存)。无会话返回 null;**调用方不得缓存/落盘**,用完即弃。 */
    public static byte[] dataKey() {
        return hasSession() ? dataKey : null;
    }

    /** 数据密钥的服务端版本号(0=无会话)。服务端换钥重加密后自增,客户端据此重载离线数据。 */
    public static int dataKeyVersion() {
        return dataKeyVer;
    }

    public static byte[] releaseKeyFor(String version, String ciphertextDigest) {
        synchronized (Waypoints.class) {
            byte[] key = releaseKey;
            if (!hasSession() || key == null || key.length != 32
                    || version == null || ciphertextDigest == null
                    || !version.equals(releaseKeyVersion)
                    || !ciphertextDigest.equalsIgnoreCase(releaseKeyDigest)) return null;
            return key.clone();
        }
    }

    /** Optional immutable delta, authorized only by the signed claim and its full-release identity. */
    public static ReleaseDelta releaseDeltaFor(String version, String fullCipherDigest) {
        synchronized (Waypoints.class) {
            ReleaseDelta delta = releaseDelta;
            if (!hasSession() || !hasFreshSession() || releaseKey == null || releaseKey.length != 32
                    || delta == null || version == null || fullCipherDigest == null
                    || !version.equals(releaseKeyVersion) || !fullCipherDigest.equalsIgnoreCase(releaseKeyDigest)
                    || !version.equals(delta.targetVersion())
                    || !fullCipherDigest.equalsIgnoreCase(delta.fullCipherSha256())) return null;
            return delta;
        }
    }

    /** 最近一次拒绝原因(诊断用;""=无)。 */
    public static String lastDenyReason() {
        return lastDenyReason;
    }

    /**
     * Wake the session scheduler after a new dynamic key is installed. The old
     * key request may still be in flight; its callback is guarded by the request
     * snapshot below and cannot impose the old 60 second backoff on the new key.
     */
    public static void onKeyReady() {
        // A first-entry detection nonce must survive the enrollment it requested.
        clearState("身份密钥已更新", true);
        nextAttemptAt = 0L;
        retryDelayMs = RETRY_MIN_MS;
    }

    /**
     * 销毁会话:密钥数组清零 + 恢复默认飞行参数。退出服务器/关机/密钥被吊销时调用。
     * 不清离线数据(本会话已解密在内存的结构索引不回收,下次会话重新取钥)。
     */
    public static void clear(String reason) {
        CONNECTION_SIGNALS.clear();
        pendingTaskHint = null;
        clearState(reason, true);
    }

    private static void clearState(String reason, boolean clearObservations) {
        synchronized (Waypoints.class) {
        byte[] k = dataKey;
        dataKey = null;
        if (k != null) {
            Arrays.fill(k, (byte) 0);
        }
        byte[] updater = releaseKey;
        releaseKey = null;
        releaseKeyVersion = "";
        releaseKeyDigest = "";
        releaseDelta = null;
        if (updater != null) Arrays.fill(updater, (byte) 0);
        disarm();
        if (clearObservations) {
            SessionObservations.clear();
            verifyBotNames = new String[0];
        }
        nextPresenceAt = 0L;
        sessionEpoch++; // 在途应答作废(否则退出世界后到达的第一段应答会把 armed 复活)
        verifyEchoLogged = false;
        verifyConfirmation = null;
        lastEchoAt = 0L;
        lastEchoCode = "";
        // 会话边界:拒绝原因也复位
        lastDenyReason = "";
        leaseUntil = 0L;
        dataKeyVer = 0;
        retryDelayMs = RETRY_MIN_MS;
        nextAttemptAt = 0L;
        loggedActive = false;
        AUTHORIZATION_NOTICES.reset();
        // 点位包:内存态销毁(密文留盘,无密钥不可用);下次进服重新同步
        waypointsDone = false;
        waypointsApplied = false;
        waypointsAttempts = 0;
        waypointsNextTryAt = 0L;
        Waypoints.clearSession();
        initializationMetadataFailure = "";
        initializationTownsFailure = "";
        townApplied = false;
        // 小镇数据:会话态清空(本地档案/自己抓的 home 留盘);下次进服重新同步
        townDone = false;
        townAttempts = 0;
        townNextTryAt = 0L;
        townArchiveFetched = false;
        townLastSyncTown = "";
        cn.oleda.find.town.TownPoints.clearSession();
        FlightParams.clearServerParameters();
        if (k != null) {
            System.out.println("[Oleda][session] 会话已销毁(" + reason + "),密钥内存已清零,恢复默认飞行参数");
        }
        }
    }

    // ── 取参 ────────────────────────────────────────────────────────────────

    /** 两步取参:① /session/attest 要挑战(服务端策略 off 时回 required:false 直接跳过)
     *  ② 带上挑战应答请求 /session。自检不通过则不请求,保留默认飞行参数。 */
    private static void fetchAsync(FindConfig config, String player) {
        if (!INFLIGHT.compareAndSet(false, true)) {
            return;
        }
        IntegrityCheck.warmUp();
        if (!IntegrityCheck.selfCheckPassed()) {
            if (!IntegrityCheck.selfCheckPending()) {
                lastDenyReason = "客户端完整性校验失败: " + IntegrityCheck.selfCheckDetail();
            }
            nextAttemptAt = System.currentTimeMillis()
                    + (IntegrityCheck.selfCheckPending() ? 1_000L : RETRY_MIN_MS);
            INFLIGHT.set(false); // 结论与日志在 IntegrityCheck;不请求会话(默认参数保持生效)
            return;
        }
        final int gen = sessionEpoch;
        final String requestKid = FastArrivalKeyManager.currentKid();
        final String requestKey = FastArrivalKeyManager.currentKey();
        if (requestKid == null || requestKid.isBlank() || requestKey == null || requestKey.isBlank()) {
            INFLIGHT.set(false);
            return;
        }
        String cv = clientVersion();
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        plain.addProperty("cv", cv);
        plain.addProperty("flavor", FLAVOR);
        JsonObject body = sealOrNull(plain, ATTEST_AAD, requestKey, requestKid);
        if (body == null) {
            INFLIGHT.set(false);
            return;
        }
        post(config, ATTEST_ENDPOINT, body, (status, respBody) -> {
            if (gen != sessionEpoch) {
                INFLIGHT.set(false);
                return;
            }
            if (!isCurrentKey(requestKid, requestKey)) {
                // A newer enroll completed while this request was in flight.
                // Drop any stale status so it cannot invalidate or delay the new key.
                nextAttemptAt = 0L;
                INFLIGHT.set(false);
                return;
            }
            if (status == 401) {
                if (!isCurrentKey(requestKid, requestKey)) {
                    // A newer enroll completed while this request was in flight.
                    // Drop the stale result and let the next tick use the new key.
                    nextAttemptAt = 0L;
                    INFLIGHT.set(false);
                    return;
                }
                FastArrivalKeyManager.invalidate();
                scheduleRetry("密钥被拒(401)", false);
                INFLIGHT.set(false);
                return;
            }
            JsonObject attest = null;
            if (status == 200) {
                attest = challengeAnswer(respBody, requestKey);
            }
            // 挑战请求失败/被拒/无挑战:仍直接尝试会话(服务端 off/warn 放行,enforce 会在应答里拒绝)
            sendSession(config, player, cv, attest, gen, requestKid, requestKey);
        });
    }

    /** 解析挑战应答并算出哈希答案;required:false 或解析失败返回 null(按无挑战走)。 */
    private static JsonObject challengeAnswer(String respBody) {
        return challengeAnswer(respBody, FastArrivalKeyManager.currentKey());
    }

    private static JsonObject challengeAnswer(String respBody, String requestKey) {
        try {
            JsonObject envelope = JsonParser.parseString(respBody).getAsJsonObject();
            PublicKey pub = publicKey();
            if (pub == null) {
                return null;
            }
            String sigB64 = envelope.has("s") ? envelope.get("s").getAsString() : null;
            if (sigB64 == null || !verifySignature(pub, envelope, sigB64)) {
                return null;
            }
            JsonObject json = FastArrivalCrypto.open(envelope, requestKey, "resp");
            if (!json.has("required") || !json.get("required").getAsBoolean()
                    || !json.has("nonce") || !json.has("classes")) {
                return null;
            }
            java.util.List<String> classes = new java.util.ArrayList<>();
            for (var el : json.getAsJsonArray("classes")) {
                classes.add(el.getAsString());
            }
            Map<String, String> hashes = IntegrityCheck.hashClasses(classes);
            JsonObject hashesJson = new JsonObject();
            hashes.forEach(hashesJson::addProperty);
            JsonObject attest = new JsonObject();
            attest.addProperty("nonce", json.get("nonce").getAsString());
            attest.add("hashes", hashesJson);
            return attest;
        } catch (Exception e) {
            return null;
        }
    }

    private static void sendSession(FindConfig config, String player, String cv, JsonObject attest, int gen,
            String requestKid, String requestKey) {
        if (gen != sessionEpoch || !isCurrentKey(requestKid, requestKey)) {
            INFLIGHT.set(false);
            return;
        }
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        plain.addProperty("cv", cv);
        plain.addProperty("flavor", FLAVOR);
        if (attest != null) {
            plain.add("attest", attest);
        }
        JsonObject body = sealOrNull(plain, AAD, requestKey, requestKid);
        if (body == null) {
            INFLIGHT.set(false);
            return;
        }
        post(config, ENDPOINT, body, (status, respBody) -> {
            try {
                if (gen != sessionEpoch) return;
                if (!isCurrentKey(requestKid, requestKey)) {
                    // A newer enroll completed while this request was in flight.
                    // Do not let a stale response activate or invalidate the new session.
                    nextAttemptAt = 0L;
                    return;
                }
                if (status < 0) {
                    scheduleRetry("网络异常", false);
                    return;
                }
                if (status == 401) {
                    // 密钥被服务端拒绝:交给既有失效流程重新 enroll
                    FastArrivalKeyManager.invalidate();
                    scheduleRetry("密钥被拒(401)", false);
                    return;
                }
                if (status == 403) {
                    String reason = extractError(respBody);
                    if ("player_not_online".equals(reason)) {
                        retryDelayMs = PRESENCE_RETRY_MS;
                        scheduleRetry(reason, false);
                        return;
                    }
                    lastDenyReason = reason;
                    scheduleRetry(reason, true);
                    return;
                }
                if (status != 200) {
                    scheduleRetry("HTTP " + status, false);
                    return;
                }
                synchronized (Waypoints.class) {
                    handleBootstrap(respBody, player, gen, requestKey);
                }
            } finally {
                INFLIGHT.set(false);
            }
        });
    }

    private static String clientVersion() {
        try {
            return FabricLoader.getInstance().getModContainer("oleda")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("dev");
        } catch (Throwable ignored) {
            return "dev";
        }
    }

    private static JsonObject sealOrNull(JsonObject plain, String aad) {
        return sealOrNull(plain, aad, FastArrivalKeyManager.currentKey(), FastArrivalKeyManager.currentKid());
    }

    private static JsonObject sealOrNull(JsonObject plain, String aad, String key, String kid) {
        try {
            JsonObject body = FastArrivalCrypto.seal(plain, key, aad);
            body.addProperty("kid", kid);
            return body;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isCurrentKey(String requestKid, String requestKey) {
        return java.util.Objects.equals(requestKid, FastArrivalKeyManager.currentKid())
                && java.util.Objects.equals(requestKey, FastArrivalKeyManager.currentKey());
    }

    private interface RespHandler {
        void accept(int status, String body);
    }

    /** 统一的信封 POST:status<0 表示网络异常/地址非法。 */
    private static void post(FindConfig config, String endpoint, JsonObject body, RespHandler handler) {
        post(config, endpoint, body, Duration.ofMillis(HTTP_TIMEOUT_MS), handler);
    }

    private static void post(FindConfig config, String endpoint, JsonObject body, Duration timeout,
            RespHandler handler) {
        // 统一走 ApiHttp：不走系统代理、失败自动换 HTTP/1.1 重试一次、异常打全
        // （2026-09-25 故障：这里原来把异常吞了，服务端一个包都没收到却只报「网络异常」）
        String base = config == null || config.fastArrivalApiUrl == null
                ? "" : config.fastArrivalApiUrl.trim();
        cn.oleda.find.ApiHttp.postJson(base + endpoint, body.toString(), "session" + endpoint, timeout,
                handler::accept);
    }

    /** 验签 + 用给定密钥开信封。验签失败/解密失败返回 null(重试策略由调用方给)。 */
    private static JsonObject openSigned(String responseBody, String key) throws Exception {
        return openSigned(responseBody, key, 60_000L);
    }

    private static JsonObject openSigned(String responseBody, String key, long maxAgeMs) throws Exception {
        JsonObject envelope = JsonParser.parseString(responseBody).getAsJsonObject();
        // ① 先验服务端身份(Ed25519):链路上没有服务端私钥就伪造不出这个签名
        PublicKey pub = publicKey();
        if (pub == null) {
            System.out.println("[Oleda][session] 可信公钥不可用,拒绝未验签应答");
            return null;
        }
        String sigB64 = envelope.has("s") ? envelope.get("s").getAsString() : null;
        if (sigB64 == null || !verifySignature(pub, envelope, sigB64)) {
            System.out.println("[Oleda][session] 服务端签名验证失败,整包丢弃");
            return null;
        }
        // ② 信封解密(玩家密钥或会话密钥,AEAD + HMAC)
        return FastArrivalCrypto.open(envelope, key, "resp", maxAgeMs);
    }

    /** First response only arms an opaque v3 attempt; legacy one-shot key grants are rejected. */
    private static void handleBootstrap(String responseBody, String player, int gen, String requestKey) {
        if (gen != sessionEpoch || !java.util.Objects.equals(requestKey, FastArrivalKeyManager.currentKey())) {
            return; // 会话已销毁(退出世界)后到达的在途应答:整包丢弃,不得复活 armed
        }
        try {
            JsonObject json = openSigned(responseBody, requestKey);
            if (json == null) {
                scheduleRetry("服务端签名无效", false);
                return;
            }
            String kid = FastArrivalKeyManager.currentKid();
            String id = str(json, "sessionId");
            if (gen != sessionEpoch || !isCurrentKey(kid, requestKey)) return;
            if (!isV3(json) || !"waiting".equals(str(json, "phase"))
                    || !kid.equals(str(json, "kid")) || !player.equals(str(json, "player"))
                    || !id.matches("[A-Za-z0-9_-]{22}")
                    || json.has("sessionKey") || json.has("dataKey") || json.has("releaseKey")
                    || json.has("leaseUntil") || json.has("params")) {
                scheduleRetry("服务器等待授权载荷无效", false);
                return;
            }
            if (leaseUntil != 0L || dataKey != null || releaseKey != null) {
                clearState("等待服务器重新授权", false);
            }
            // bot 名单(加密下发):用于识别校验私信来源;老服务器不带此字段则保持现状
            if (json.has("verifyBots") && json.get("verifyBots").isJsonArray()) {
                java.util.List<String> names = new java.util.ArrayList<>();
                for (var el : json.getAsJsonArray("verifyBots")) {
                    if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                        names.add(el.getAsString());
                    }
                }
                verifyBotNames = names.toArray(new String[0]);
            }
            sessionId = id;
            SessionObservations.bind(id, kid, requestKey);
            lastClaimAt = 0;
            lastClaimStarted = Long.MIN_VALUE;
            nextClaimAt = System.currentTimeMillis() + CLAIM_MIN_INTERVAL_MS;
            armed = true;
            armedAtMs = System.currentTimeMillis();
            retryDelayMs = RETRY_MIN_MS;
            nextAttemptAt = 0L;
            System.out.println("[Oleda][session] 会话已建立，正在等待服务器授权");
        } catch (Exception e) {
            scheduleRetry("应答解析失败: " + e, false);
        }
    }

    /** 两段式第二段:静默 claim。未放行(425)/网络异常 → 固定节奏稍后再试,不提示玩家。 */
    private static void claimAsync(FindConfig config, String player) {
        if (!INFLIGHT.compareAndSet(false, true)) {
            return;
        }
        final String id = sessionId;
        final String requestKid = FastArrivalKeyManager.currentKid();
        final String requestKey = FastArrivalKeyManager.currentKey();
        if (!armed || id == null || requestKid == null || requestKey == null) {
            INFLIGHT.set(false);
            return;
        }
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        plain.addProperty("cv", clientVersion());
        plain.addProperty("flavor", FLAVOR);
        JsonObject body = sealOrNull(plain, CLAIM_AAD, requestKey, requestKid);
        if (body == null) {
            INFLIGHT.set(false);
            return;
        }
        final int gen = sessionEpoch;
        lastClaimAt = System.currentTimeMillis();
        final long claimStarted = System.nanoTime();
        lastClaimStarted = claimStarted;
        post(config, CLAIM_ENDPOINT, body, (status, respBody) -> {
            try {
                synchronized (Waypoints.class) {
                    if (!currentAttempt(gen, requestKid, requestKey, id)) {
                        return; // 会话已销毁(退出世界)后到达的在途应答:整包丢弃
                    }
                    if (status == 200) {
                        System.out.println("[Oleda][session] 结构索引授权 HTTP=200 耗时="
                                + java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - claimStarted) + "ms");
                        claimApply(respBody, player, requestKid, requestKey, id, gen);
                        return;
                    }
                    if (status == 401) {
                        FastArrivalKeyManager.invalidate();
                        disarm();
                        scheduleRetry("密钥被拒(401)", false);
                        return;
                    }
                    if (status == 403) {
                        disarm();
                        scheduleRetry(extractError(respBody), true);
                        return;
                    }
                    if (status == 409) {
                        // no_session:服务端没有第一段记录(重启/回收)→ 重新走两段式
                        disarm();
                        nextAttemptAt = 0L;
                        return;
                    }
                    nextClaimAt = lastClaimAt + CLAIM_INTERVAL_MS;
                }
            } finally {
                INFLIGHT.set(false);
            }
        });
    }

    /** The authorized response uses the same authenticated identity key as the waiting request. */
    private static void claimApply(String responseBody, String player, String requestKid, String requestKey,
            String id, int gen) {
        if (!armed || !currentAttempt(gen, requestKid, requestKey, id)) return;
        try {
            JsonObject json = openSigned(responseBody, requestKey);
            if (!currentAttempt(gen, requestKid, requestKey, id)) return;
            if (!boundPayload(json, player, requestKid, id)) {
                disarm();
                scheduleRetry("服务器数据授权载荷无效", false);
                return;
            }
            applyPayload(json, player);
            if (System.currentTimeMillis() < leaseUntil) {
                armed = false;
                armedAtMs = 0L;
                nextClaimAt = 0L;
                nextPresenceAt = System.currentTimeMillis() + PRESENCE_INTERVAL_MS;
            } else disarm();
        } catch (Exception e) {
            disarm();
            scheduleRetry("应答解析失败: " + e, false);
        }
    }

    private static boolean isV3(JsonObject json) {
        return json != null && json.has("v") && json.get("v").isJsonPrimitive()
                && json.get("v").getAsJsonPrimitive().isNumber() && "3".equals(json.get("v").getAsString());
    }

    private static boolean boundPayload(JsonObject json, String player, String kid, String id) {
        return isV3(json) && kid.equals(str(json, "kid")) && player.equals(str(json, "player"))
                && id.equals(str(json, "sessionId"));
    }

    private static boolean currentAttempt(int gen, String kid, String key, String id) {
        return gen == sessionEpoch && id != null && id.equals(sessionId) && isCurrentKey(kid, key);
    }

    private static boolean presenceDue(long now) {
        return !armed && sessionId != null && now < leaseUntil && now >= nextPresenceAt;
    }

    private static void presenceAsync(FindConfig config, String player) {
        if (!INFLIGHT.compareAndSet(false, true)) return;
        final int gen = sessionEpoch;
        final String id = sessionId;
        final String requestKid = FastArrivalKeyManager.currentKid();
        final String requestKey = FastArrivalKeyManager.currentKey();
        if (armed || !currentAttempt(gen, requestKid, requestKey, id)) {
            INFLIGHT.set(false);
            return;
        }
        nextPresenceAt = System.currentTimeMillis() + PRESENCE_INTERVAL_MS;
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        JsonObject body = sealOrNull(plain, PRESENCE_AAD, requestKey, requestKid);
        if (body == null) {
            INFLIGHT.set(false);
            return;
        }
        post(config, PRESENCE_ENDPOINT, body, (status, response) -> {
            try {
                synchronized (Waypoints.class) {
                    handlePresenceResponse(status, response, player, gen, requestKid, requestKey, id);
                }
            } finally { INFLIGHT.set(false); }
        });
    }

    private static void handlePresenceResponse(int status, String response, String player, int gen,
            String requestKid, String requestKey, String id) {
        if (armed || !currentAttempt(gen, requestKid, requestKey, id)) return;
        if (status == 425) {
            return; // A transient pending response must not revoke this connection's completed authorization.
        } else if (status == 409) {
            clearState("服务器要求重新确认在线状态", false);
        } else if (status == 401) {
            FastArrivalKeyManager.invalidate();
        } else if (status == 403) {
            clearState("服务器撤销在线授权", false);
            scheduleRetry(extractError(response), true);
        } else if (status == 200) {
            try {
                JsonObject json = openSigned(response, requestKey);
                if (!currentAttempt(gen, requestKid, requestKey, id)) return;
                if (!boundPayload(json, player, requestKid, id) || !json.has("ok")
                        || !json.get("ok").getAsBoolean() || !json.has("authorized")
                        || !json.get("authorized").getAsBoolean()) {
                    clearState("服务器在线授权应答无效", false);
                }
            } catch (Exception invalid) {
                clearState("服务器在线授权应答无效", false);
            }
        }
    }

    /** Forget the attempt id without retaining any authorization material. */
    private static void disarm() {
        sessionId = null;
        SessionObservations.unbind();
        armed = false;
        armedAtMs = 0L;
        nextClaimAt = 0L;
    }

    // ── 私聊挑战回传(2026-09-19 晚)──────────────────────────────────────────
    // 服务器让随机在线 bot 私信一枚一次性码;本类只做两件事:认出这条私信(按服务器
    // 下发的 bot 名单 + 固定格式)、把「码 + bot 信息」用玩家密钥信封回传。
    // 没有任何校验逻辑、不记录任何内容(校验全在服务器;回传成败一律静默)。

    /** Connection detection replies never authorize data; task hints only wake an authenticated read. */
    public static boolean onClientSignalWhisper(String text, String senderName) {
        Minecraft current = Minecraft.getInstance();
        String recipient = current == null || current.player == null ? null : current.player.getName().getString();
        var signal = ClientConnectionSignals.parse(text, senderName, verifyBotNames, recipient);
        if (signal == null) return false;
        try {
            Minecraft mc = Minecraft.getInstance();
            FindConfig config = OledaFind.config();
            if (mc == null || mc.player == null || mc.level == null || config == null) return true;
            wasInWorld = true;
            String player = mc.player.getName().getString();
            String uuid = mc.player.getUUID().toString();
            long now = System.currentTimeMillis();
            if (signal.detection()) {
                CONNECTION_SIGNALS.offer(signal.code(), player, uuid, now);
                FastArrivalKeyManager.ensureEnrolled(mc);
            } else if (verifyBotNames.length > 0) {
                cn.oleda.find.FastArrivalClient.onServerTaskHint();
            } else {
                pendingTaskHint = new PendingTaskHint(signal.sender(), player, uuid, now + 15_000L);
            }
        } catch (Throwable ignored) {
            // Chat hooks can run during world teardown; no message text is retained.
        }
        return true;
    }

    private static void sendPendingClientDetection(FindConfig config, Minecraft mc) {
        String player = mc.player.getName().getString();
        String code = CONNECTION_SIGNALS.take(player, mc.player.getUUID().toString(),
                FastArrivalKeyManager.isReady(), System.currentTimeMillis());
        if (code == null) return;
        int generation = sessionEpoch;
        String requestKid = FastArrivalKeyManager.currentKid();
        String requestKey = FastArrivalKeyManager.currentKey();
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        plain.addProperty("code", code);
        JsonObject body = sealOrNull(plain, CLIENT_CONFIRM_AAD, requestKey, requestKid);
        if (body == null) return;
        post(config, CLIENT_CONFIRM_ENDPOINT, body, (status, response) -> {
            if (status != 200 || generation != sessionEpoch || !isCurrentKey(requestKid, requestKey)) return;
            try {
                JsonObject json = openSigned(response, requestKey);
                if (!isV3(json) || !json.has("ok") || !json.get("ok").getAsBoolean()) return;
                // An authenticated connection acknowledgment deliberately installs no session or keys.
            } catch (Exception ignored) {
                // Detection is one reply per nonce; normal enrollment and session polling continue.
            }
        });
    }

    /** 系统聊天路径(ALLOW_GAME):发送者名字在消息文本里。 */
    public static boolean onVerifyWhisper(String text) {
        return onVerifyWhisper(text, null);
    }

    /**
     * 校验私信统一处理:senderName = 玩家/伪装聊天路径的发送者(系统聊天传 null,名字在文本里)。
     * 返回 true = 是校验私信(调用方应吞掉不显示)。mod 只做识别 + 回传,没有任何校验判断。
     */
    public static boolean onVerifyWhisper(String text, String senderName) {
        if (text == null || !text.contains("正在校验服务器")) {
            return false;
        }
        java.util.regex.Matcher m = VERIFY_WHISPER_PATTERN.matcher(text);
        if (!m.find()) {
            return false;
        }
        // 来源必须是服务器下发的 bot 名单里的账号(名单未送达时先按格式收;终审在服务器)
        String[] names = verifyBotNames;
        if (names.length > 0) {
            boolean known = false;
            for (String n : names) {
                if (n.isEmpty()) {
                    continue;
                }
                if (senderName != null ? n.equalsIgnoreCase(senderName) : text.contains(n)) {
                    known = true;
                    break;
                }
            }
            if (!known) {
                return false;
            }
        }
        // 回传节流与同码去重:伪造消息只被吞掉、不产生回传(服务器那边也不会计错码)
        long now = System.currentTimeMillis();
        String code = m.group(2);
        boolean throttled = now - lastEchoAt < ECHO_MIN_INTERVAL_MS
                || (code.equals(lastEchoCode) && now - lastEchoAt < ECHO_DEDUP_MS);
        if (!throttled) {
            lastEchoAt = now;
            lastEchoCode = code;
            sendVerifyEcho(m.group(1), code);
        }
        return true; // 吞掉:验证类私信不显示、不进聊天记录(玩家零打扰)
    }

    /** 把「码 + bot 信息」封进玩家密钥信封回传;不处理结果(下一枚心跳码会再来)。 */
    private static void sendVerifyEcho(String botId, String code) {
        try {
            FindConfig config = OledaFind.config();
            Minecraft mc = Minecraft.getInstance();
            if (config == null || mc == null || mc.player == null || !FastArrivalKeyManager.isReady()) {
                return;
            }
            JsonObject plain = new JsonObject();
            plain.addProperty("player", mc.player.getName().getString());
            plain.addProperty("code", code);
            plain.addProperty("botId", botId);
            int generation = sessionEpoch;
            String requestKid = FastArrivalKeyManager.currentKid();
            String requestKey = FastArrivalKeyManager.currentKey();
            JsonObject body = sealOrNull(plain, VERIFY_AAD, requestKey, requestKid);
            if (body == null) {
                return;
            }
            if (!verifyEchoLogged) {
                verifyEchoLogged = true;
                System.out.println("[Oleda][session] 校验私信已回传");
            }
            post(config, VERIFY_ENDPOINT, body, (status, respBody) -> {
                if (status != 200 || generation != sessionEpoch || requestKey == null
                        || !isCurrentKey(requestKid, requestKey)) return;
                try {
                    JsonObject confirmation = openSigned(respBody, requestKey);
                    if (confirmation == null || !confirmation.has("ok")
                            || !confirmation.get("ok").getAsBoolean()) return;
                    synchronized (Waypoints.class) {
                        if (generation == sessionEpoch && isCurrentKey(requestKid, requestKey))
                            verifyConfirmation = new VerifyConfirmation(generation, System.nanoTime());
                    }
                } catch (Exception ignored) {
                    // An invalid confirmation leaves the bounded fallback polling in place.
                }
            });
        } catch (Throwable ignored) {
            // 聊天回调里绝不抛出(渲染链上抛异常会伤聊天显示)
        }
    }

    // ── 点位包同步(2026-09-21,点位选择界面数据源)────────────────────────────
    // 自动同步仅返回已签名的点位、群组及资源版本；图片始终读取本地。
    // 资源升级由用户放入加密包后校验安装，密钥仅保留于当前会话内存。

    /** 发起点位包同步请求;优先本地/内置密文版本,失败指数退避重试。 */
    private static void maybeFetchWaypoints(FindConfig config, String player) {
        long now = System.currentTimeMillis();
        if (now < waypointsNextTryAt) return;
        if (!WPTS_INFLIGHT.compareAndSet(false, true)) return;
        final int gen = sessionEpoch;
        final String requestKid = FastArrivalKeyManager.currentKid();
        final String requestKey = FastArrivalKeyManager.currentKey();
        if (requestKid == null || requestKid.isBlank() || requestKey == null || requestKey.isBlank()) {
            WPTS_INFLIGHT.set(false);
            return;
        }
        final int localVersion = Waypoints.availableVersion(config.dataDirectory());
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        plain.addProperty("pv", localVersion);
        plain.addProperty("metadataOnly",true);
        plain.addProperty("resourcePackFormat",1);
        JsonObject body = sealOrNull(plain, WPTS_AAD, requestKey, requestKid);
        if (body == null) {
            WPTS_INFLIGHT.set(false);
            return;
        }
        final long started = System.currentTimeMillis();
        System.out.println("[Oleda][waypoints] 同步请求 pv=" + localVersion);
        post(config, WPTS_ENDPOINT, body, Duration.ofMillis(WAYPOINT_HTTP_TIMEOUT_MS), (status, respBody) -> {
            System.out.println("[Oleda][waypoints] 同步响应 HTTP=" + status + " 耗时="
                    + (System.currentTimeMillis() - started) + "ms");
            // Publication and session invalidation share the same lock. An old callback
            // can neither resurrect old data nor clear a newer connection's data.
            synchronized (Waypoints.class) {
                try {
                    if (gen != sessionEpoch || !hasSession()) return;
                    if (status == 200) {
                        if (isCurrentKey(requestKid, requestKey)) applyWaypointsResponse(respBody, config, requestKey);
                        else {waypointsAttempts=0;waypointsNextTryAt=0L;}
                    } else scheduleWaypointsRetry("HTTP " + status);
                } finally {WPTS_INFLIGHT.set(false);}
            }
        });
    }

    /** 处理同步应答:解信封(验签)→ 取版本/密钥 → 整包或本地密文解密装载。 */
    private static void applyWaypointsResponse(String respBody, FindConfig config, String requestKey) {
        byte[] key = null;
        try {
            JsonObject json = openSigned(respBody, requestKey, WAYPOINT_RESPONSE_MAX_AGE_MS);
            if (json == null) {
                waypointsGiveUpOnce("服务端签名无效");
                return;
            }
            String status = json.has("status") ? json.get("status").getAsString() : "";
            int version = json.has("version") ? json.get("version").getAsInt() : 0;
            String keyB64 = json.has("key") ? json.get("key").getAsString() : null;
            if (keyB64 == null || version <= 0) {
                waypointsGiveUpOnce("应答缺字段");
                return;
            }
            key = B64URL.decode(keyB64);
            if (key.length != 32) {
                waypointsGiveUpOnce("密钥长度异常");
                return;
            }
            System.out.println("[Oleda][waypoints] 服务端状态=" + status + " v" + version);
            long unpackStarted = System.currentTimeMillis();
            boolean ok;
            if("metadata".equals(status)) {
                if (!waypointsApplied && json.has("localKey")) {
                    byte[] localKey=B64URL.decode(json.get("localKey").getAsString());
                    try {
                        if (!Waypoints.applyCached(config.dataDirectory(), localKey, json.get("localVersion").getAsInt())) {
                            // A stale local image snapshot must not prevent signed metadata or download setup.
                            Waypoints.writeLocalVersion(config.dataDirectory(), 0);
                        }
                    } finally { zero(localKey); }
                }
                ok=Waypoints.applyMetadata(json);
                if(ok)cn.oleda.find.ResourceUpdates.configureAuthorized(config.dataDirectory(),json,key);
            } else if("current".equals(status)) {
                ok=Waypoints.applyCached(config.dataDirectory(),key,version);
            } else {
                // Older servers must never silently restore automatic image downloads.
                waypointsGiveUpOnce("等待服务端元数据同步支持");return;
            }
            if (!ok) {
                waypointsGiveUpOnce("点位包解密失败(已清版本号,稍后重取)");
                return;
            }
            waypointsDone = true;
            waypointsRefreshAt = System.currentTimeMillis() + 120_000L
                    + java.util.concurrent.ThreadLocalRandom.current().nextLong(30_000L);
            waypointsApplied = true;
            initializationMetadataFailure = "";
            System.out.println("[Oleda][session] 点位包就绪 v" + version + "(" + Waypoints.points().size()
                    + " 点, " + Waypoints.imageCount() + " 图, 解包 "
                    + (System.currentTimeMillis() - unpackStarted) + "ms)");
        } catch (Exception e) {
            waypointsGiveUpOnce("应答解析失败: " + e + (e.getCause() == null ? "" : " / " + e.getCause().getMessage()));
        } finally {
            // 任何早退/异常路径都清零密钥(评审 2026-09-21:此前 pkg 字段异常时 key 会泄漏在堆上)
            zero(key);
        }
    }

    private static void waypointsGiveUpOnce(String reason) {
        scheduleWaypointsRetry(reason);
    }

    /** Retry until the active lease ends; transient package assembly must not leave the UI empty forever. */
    private static void scheduleWaypointsRetry(String reason) {
        initializationMetadataFailure = "点位元数据同步失败，稍后自动重试：" + reason;
        waypointsAttempts = Math.min(waypointsAttempts + 1, 8);
        int shift = Math.min(waypointsAttempts - 1, 4);
        long delay = Math.min(WPTS_RETRY_MAX_MS, WPTS_RETRY_MS << shift);
        waypointsNextTryAt = System.currentTimeMillis() + delay;
        System.out.println("[Oleda][session] 点位包同步未成功(" + reason + ")," + (delay / 1000)
                + "s 后重试");
    }

    // ── 小镇传送点同步(2026-09-24)───────────────────────────────────────────
    // 口径(用户定稿):进服后同步一次 —— 小镇名单(本地识别的白名单+云端校验)/ bot 点位
    // (椰汁橙=nk12、潮汐亭=nk34,带坐标的才可用)/ 在线 bot 快照/ 自己的 home 记录;
    // 识别出的小镇若不在两个特殊小镇里,再补取一次该小镇的档案(phome/ts)。
    // 失败 30s 重试,3 次放弃(不打扰玩家)。
    private static final String TOWN_AAD = "POST /v1/fast-arrivals/town-points/sync";
    private static final String TOWN_ENDPOINT = "/v1/fast-arrivals/town-points/sync";

    private static void maybeFetchTownPoints(FindConfig config, net.minecraft.client.player.LocalPlayer player) {
        long now = System.currentTimeMillis();
        if (now < townNextTryAt) return;
        if (!TOWN_INFLIGHT.compareAndSet(false, true)) return;
        final int gen = sessionEpoch;
        // 玩家实体只能在主线程读:这里(主线程)先把识别用的文本取好,HTTP 应答线程只做纯匹配
        final String nameHint = TownDetect.nameHint(player);
        String town = TownPoints.town();
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player.getName().getString());
        if (!town.isEmpty()) {
            plain.addProperty("town", town);
        }
        JsonObject body = sealOrNull(plain, TOWN_AAD);
        if (body == null) {
            TOWN_INFLIGHT.set(false);
            return;
        }
        post(config, TOWN_ENDPOINT, body, (status, respBody) -> {
            if (gen != sessionEpoch) {
                TOWN_INFLIGHT.set(false);
                return; // 会话已销毁:丢弃
            }
            if (status != 200) {
                try {
                    townGiveUpOnce("HTTP " + status);
                } finally {
                    TOWN_INFLIGHT.set(false);
                }
                return;
            }
            // 落库回主线程:客户端线程和寻路正在遍历 TownPoints 的名单、点位和 home 表,
            // 应答线程直接改表会撞上。在途标记等主线程真正处理完才放开。
            Runnable apply = () -> {
                try {
                    if (gen == sessionEpoch) applyTownResponse(respBody, nameHint, town);
                } finally {
                    TOWN_INFLIGHT.set(false);
                }
            };
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.isSameThread()) apply.run();
            else mc.execute(apply);
        });
    }

    private static void applyTownResponse(String respBody, String nameHint, String requestedTown) {
        try {
            JsonObject json = openSigned(respBody, FastArrivalKeyManager.currentKey());
            if (json == null) {
                townGiveUpOnce("服务端签名无效");
                return;
            }
            java.util.List<String> towns = new java.util.ArrayList<>();
            if (json.has("towns") && json.get("towns").isJsonArray()) {
                for (var el : json.getAsJsonArray("towns")) {
                    if (el.isJsonPrimitive()) towns.add(el.getAsString());
                }
            }
            java.util.List<TownPoints.CloudPoint> points = new java.util.ArrayList<>();
            for (String field : java.util.List.of("botPoints", "walkOnlyPoints")) {
                if (!json.has(field) || !json.get(field).isJsonArray()) continue;
                for (var el : json.getAsJsonArray(field)) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    points.add(new TownPoints.CloudPoint(
                            str(o, "key"), str(o, "name"), str(o, "group"), str(o, "method"), str(o, "arg"),
                            dbl(o, "x"), dbl(o, "y"), dbl(o, "z"), normDim(str(o, "dimension")),
                            field.equals("walkOnlyPoints")));
                }
            }
            java.util.List<TownPoints.BotInfo> bots = new java.util.ArrayList<>();
            if (json.has("bots") && json.get("bots").isJsonArray()) {
                for (var el : json.getAsJsonArray("bots")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    bots.add(new TownPoints.BotInfo(
                            str(o, "id"), str(o, "name"),
                            o.has("online") && o.get("online").isJsonPrimitive() && o.get("online").getAsBoolean(),
                            str(o, "status"),
                            o.has("x") && o.get("x").isJsonPrimitive() ? o.get("x").getAsDouble() : null,
                            o.has("y") && o.get("y").isJsonPrimitive() ? o.get("y").getAsDouble() : null,
                            o.has("z") && o.get("z").isJsonPrimitive() ? o.get("z").getAsDouble() : null));
                }
            }
            TownPoints.applyCloud(towns, points, bots);
            // 自己的 home(云端回传;本地没有或云端更新的才覆盖)
            if (json.has("homes") && json.get("homes").isJsonObject()) {
                java.util.Map<String, TownPoints.Entry> cloudHomes = new java.util.LinkedHashMap<>();
                for (var e : json.getAsJsonObject("homes").entrySet()) {
                    if (!e.getValue().isJsonObject()) continue;
                    JsonObject o = e.getValue().getAsJsonObject();
                    cloudHomes.put(e.getKey(), new TownPoints.Entry(
                            dbl(o, "x"), dbl(o, "y"), dbl(o, "z"), normDim(str(o, "dimension")), (long) dbl(o, "at")));
                }
                TownPoints.mergeCloudHomes(cloudHomes);
            }
            // 小镇档案(带 town 请求时才有)
            if (!requestedTown.isEmpty() && json.has("archive") && json.get("archive").isJsonObject()) {
                JsonObject rec = json.getAsJsonObject("archive");
                TownPoints.Entry ts = null;
                if (rec.has("ts") && rec.get("ts").isJsonObject()) {
                    JsonObject o = rec.getAsJsonObject("ts");
                    ts = new TownPoints.Entry(dbl(o, "x"), dbl(o, "y"), dbl(o, "z"),
                            normDim(str(o, "dimension")), (long) dbl(o, "at"));
                }
                java.util.Map<String, TownPoints.Entry> phomes = new java.util.LinkedHashMap<>();
                if (rec.has("phomes") && rec.get("phomes").isJsonObject()) {
                    for (var e : rec.getAsJsonObject("phomes").entrySet()) {
                        if (!e.getValue().isJsonObject()) continue;
                        JsonObject o = e.getValue().getAsJsonObject();
                        phomes.put(e.getKey(), new TownPoints.Entry(dbl(o, "x"), dbl(o, "y"), dbl(o, "z"),
                                normDim(str(o, "dimension")), (long) dbl(o, "at")));
                    }
                }
                TownPoints.mergeArchive(requestedTown, new TownPoints.TownRecord(ts, phomes));
            }
            // 小镇识别(云端名单做校验)+ 非特殊小镇补取一次档案 + 每日提示
            String detected = TownDetect.detect(nameHint, towns);
            if (!detected.isEmpty() && !detected.equals(TownPoints.detectedTown())) {
                System.out.println("[Oleda][session] 小镇识别: " + detected);
                TownPoints.setDetectedTown(detected);
            }
            String town = TownPoints.town();
            boolean special = TownPoints.TOWN_NZ.equals(town) || TownPoints.TOWN_CXT.equals(town);
            if (!town.isEmpty() && !special && !townArchiveFetched) {
                townArchiveFetched = true;
                townNextTryAt = 0; // 立刻补取一次(带 town)
                return;
            }
            townDone = true;
            townApplied = true;
            initializationTownsFailure = "";
            townLastSyncTown = town;
            System.out.println("[Oleda][session] 小镇数据就绪 小镇=" + (town.isEmpty() ? "(未识别)" : town)
                    + " 名单=" + towns.size() + " bot点位=" + points.size());
            warnTownIncomplete();
        } catch (Exception e) {
            townGiveUpOnce("应答解析失败: " + e);
        }
    }

    private static void townGiveUpOnce(String reason) {
        townAttempts++;
        townNextTryAt = System.currentTimeMillis() + TOWN_RETRY_MS;
        // 连续 3 次仍失败、且飞行显示已经配好:不再自动重试(重试准备 / 重新进服 / 换小镇才会再来)。
        // 文案要跟这件事对上,不能还写「30秒后重试」。
        boolean giveUp = townAttempts >= 3
                && cn.oleda.find.onboarding.FlightVisualChoice.isConfigured(OledaFind.config());
        initializationTownsFailure = giveUp
                ? "小镇数据同步失败，已停止自动重试（用 /xfind 重试或重新进服会再试）：" + reason
                : "小镇数据同步失败，30秒后重试：" + reason;
        if (giveUp) townDone = true;
        System.out.println("[Oleda][session] 小镇数据同步未成功(" + reason + ")");
    }

    /** 每日一次(可在设置关闭):不是椰汁橙/潮汐亭 → 橙色提示数据可能不完整。 */
    private static void warnTownIncomplete() {
        FindConfig cfg = OledaFind.config();
        if (cfg == null || !cfg.townWarningDaily) return;
        String town = TownPoints.town();
        if (TownPoints.TOWN_NZ.equals(town) || TownPoints.TOWN_CXT.equals(town)) return;
        String today = java.time.LocalDate.now().toString();
        if (today.equals(TownPoints.lastWarnDate())) return;
        TownPoints.setLastWarnDate(today);
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null && cn.oleda.find.onboarding.ClientAccess.ready()) {
                mc.gui.hud.getChat().addClientSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§6⚠你的小镇数据可能不完整，可手动配置或phome"));
            }
        });
        System.out.println("[Oleda][session] 已提示小镇数据可能不完整(小镇=" + (town.isEmpty() ? "未识别" : town) + ")");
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

    private static String normDim(String dim) {
        String s = dim == null ? "" : dim.trim().toLowerCase(java.util.Locale.ROOT);
        return s.startsWith("minecraft:") ? s.substring("minecraft:".length()) : s;
    }

    /** Install data authorization only after the signed v3 claim is bound to its waiting attempt. */
    private static void applyPayload(JsonObject json, String player) {        try {
            // 载荷校验:kid 绑定 + 租约 + 密钥长度
            String kid = json.has("kid") ? json.get("kid").getAsString() : "";
            if (!kid.isEmpty() && !kid.equals(FastArrivalKeyManager.currentKid())) {
                scheduleRetry("载荷 kid 不匹配", false);
                return;
            }
            long lease = json.has("leaseUntil") ? json.get("leaseUntil").getAsLong() : 0L;
            long now = System.currentTimeMillis();
            if (lease <= now || lease > now + 30L * 24 * 3600_000L) {
                scheduleRetry("租约异常", false);
                return;
            }
            JsonObject keyObj = json.has("dataKey") && json.get("dataKey").isJsonObject()
                    ? json.getAsJsonObject("dataKey") : null;
            byte[] key = null;
            int ver = 0;
            if (keyObj != null && keyObj.has("k")) {
                key = B64URL.decode(keyObj.get("k").getAsString());
                ver = keyObj.has("ver") ? keyObj.get("ver").getAsInt() : 0;
                if (key.length != 32) {
                    zero(key);
                    scheduleRetry("数据密钥长度异常", false);
                    return;
                }
            }
            byte[] updaterKey = null;
            String updaterVersion = "";
            String updaterDigest = "";
            ReleaseDelta updaterDelta = null;
            if (json.has("releaseKey") && json.get("releaseKey").isJsonObject()) {
                JsonObject updater = json.getAsJsonObject("releaseKey");
                try {
                    updaterVersion = updater.has("version") ? updater.get("version").getAsString() : "";
                    updaterDigest = updater.has("sha256") ? updater.get("sha256").getAsString() : "";
                    updaterKey = B64URL.decode(updater.get("k").getAsString());
                    if (!updaterVersion.matches("[0-9]+\\.[0-9]+\\.[0-9]+")
                            || !updaterDigest.matches("[0-9a-fA-F]{64}")
                            || updaterKey.length != 32) {
                        if (updaterKey != null) Arrays.fill(updaterKey, (byte) 0);
                        updaterKey = null;
                        updaterVersion = "";
                        updaterDigest = "";
                    } else {
                        updaterDigest = updaterDigest.toLowerCase(Locale.ROOT);
                        updaterDelta = optionalReleaseDelta(updater, updaterVersion, updaterDigest);
                    }
                } catch (RuntimeException invalid) {
                    if (updaterKey != null) Arrays.fill(updaterKey, (byte) 0);
                    updaterKey = null;
                    updaterVersion = "";
                    updaterDigest = "";
                }
            }
            FlightParams params = json.has("params") && json.get("params").isJsonObject() && !json.getAsJsonObject("params").isEmpty()
                    ? FlightParams.fromJson(json.getAsJsonObject("params")) : null;
            // Flight tuning is optional. Authentication and data access do not depend on it.
            // A new session without overrides restores the complete built-in profile.
            byte[] old = dataKey;
            dataKey = key;
            dataKeyVer = ver;
            byte[] oldUpdater = releaseKey;
            releaseKey = updaterKey;
            releaseKeyVersion = updaterVersion;
            releaseKeyDigest = updaterDigest;
            releaseDelta = updaterDelta;
            if (oldUpdater != null) Arrays.fill(oldUpdater, (byte) 0);
            if (old != null) {
                zero(old);
            }
            leaseUntil = lease;
            if (key != null) cn.oleda.find.ResourceUpdates.onIndexAuthorization();
            retryDelayMs = RETRY_MIN_MS;
            nextAttemptAt = 0L;
            lastDenyReason = "";
            FlightParams.applyServerParameters(params);
            // 点位包:租约续期 = 新一轮机会(会话早期网络抖动导致的 3 次放弃不该钉死整个长会话;
            // 已成功装载过的不再重取)。评审 2026-09-21。
            if (!waypointsApplied) {
                waypointsDone = false;
                waypointsAttempts = 0;
                waypointsNextTryAt = 0L;
            }
            if (!loggedActive) {
                loggedActive = true;
                System.out.println("[Oleda][session] 会话激活:" + FlightParams.sourceTag() + (key != null ? " + 数据密钥 v" + ver : "")
                        + "(租约至 " + lease + "),玩家=" + player);
                // This flag is reset on every disconnect and only transitions
                // false -> true for the first authenticated payload of a
                // session. Lease renewals therefore cannot replay the notice.
                AUTHORIZATION_NOTICES.reset();
                // 2026-12-19 主人:「服务器校验弹窗不再显示(只在第一次游戏启动时连接成功显示,其余除非在设置中
                // 打开否则都不再显示)」。默认只在第一次安装的那一次连接成功时提示,之后要设置里打开才弹。
                FindConfig noticeConfig = cn.oleda.find.OledaFind.config();
                if (SessionNoticePolicy.showRegistrationSuccess(
                        noticeConfig != null && noticeConfig.launchServerCheckNotice,
                        cn.oleda.find.onboarding.ClientAccess.firstInstall())) {
                    cn.oleda.find.OverlayNotice.actionBar("§a" + SessionNoticePolicy.REGISTRATION_SUCCESS_TITLE
                            + " · 结构索引与中转已解锁");
                }
            }
        } catch (Exception e) {
            scheduleRetry("应答解析失败: " + e, false);
        }
    }

    private static ReleaseDelta optionalReleaseDelta(JsonObject updater, String version, String fullDigest) {
        try {
            if (!updater.has("delta") || !updater.get("delta").isJsonObject()) return null;
            JsonObject json = updater.getAsJsonObject("delta");
            var array = json.getAsJsonArray("sources");
            if (array == null || array.isEmpty() || array.size() > 8) return null;
            var sources = new ArrayList<ReleaseDelta.Source>();
            for (var element : array) {
                JsonObject source = element.getAsJsonObject();
                sources.add(new ReleaseDelta.Source(source.get("name").getAsString(),
                        URI.create(source.get("url").getAsString())));
            }
            ReleaseDelta delta = new ReleaseDelta(json.get("codec").getAsString(),
                    json.get("baseSha256").getAsString(), deltaBytes(json, "baseBytes"),
                    json.get("targetSha256").getAsString(), deltaBytes(json, "targetBytes"),
                    json.get("patchSha256").getAsString(), deltaBytes(json, "patchBytes"), sources,
                    json.get("fullCipherSha256").getAsString(), json.get("targetVersion").getAsString());
            return version.equals(delta.targetVersion()) && fullDigest.equals(delta.fullCipherSha256())
                    ? delta : null;
        } catch (RuntimeException invalid) {
            // Optional metadata must never invalidate an otherwise usable full-release key.
            return null;
        }
    }

    private static long deltaBytes(JsonObject json, String field) {
        var value = json.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("[1-9][0-9]{0,8}"))
            throw new IllegalArgumentException("Invalid release delta length");
        return value.getAsLong();
    }

    /** 退避重试安排;deny=true 表示这次是服务端明确拒绝(未在线等),可按上限退避。 */
    private static void scheduleRetry(String reason, boolean deny) {
        long delay = retryDelayMs;
        retryDelayMs = Math.min(RETRY_MAX_MS, retryDelayMs * 2);
        nextAttemptAt = System.currentTimeMillis() + delay;
        if (deny) {
            lastDenyReason = reason;
        }
        System.out.println("[Oleda][session] 请求会话未成功(" + reason + ")," + (delay / 1000) + "s 后重试");
    }

    // ── 签名与公钥 ──────────────────────────────────────────────────────────

    private static final String AAD = "POST /v1/fast-arrivals/session";
    private static final String ENDPOINT = "/v1/fast-arrivals/session";
    private static final String ATTEST_AAD = "POST /v1/fast-arrivals/session/attest";
    private static final String ATTEST_ENDPOINT = "/v1/fast-arrivals/session/attest";
    private static final String CLAIM_AAD = "POST /v1/fast-arrivals/session/claim";
    private static final String CLAIM_ENDPOINT = "/v1/fast-arrivals/session/claim";
    private static final String PRESENCE_AAD = "POST /v1/fast-arrivals/session/presence";
    private static final String PRESENCE_ENDPOINT = "/v1/fast-arrivals/session/presence";
    private static final String CLIENT_CONFIRM_AAD = "POST /v1/fast-arrivals/session/client-confirm";
    private static final String CLIENT_CONFIRM_ENDPOINT = "/v1/fast-arrivals/session/client-confirm";
    private static final String VERIFY_AAD = "POST /v1/fast-arrivals/session/verify";
    private static final String VERIFY_ENDPOINT = "/v1/fast-arrivals/session/verify";
    private static final String WPTS_AAD = "POST /v1/fast-arrivals/waypoints/sync";
    private static final String WPTS_ENDPOINT = "/v1/fast-arrivals/waypoints/sync";
    /** 校验私信格式:「正在校验服务器 <botN> <8位码>」(码字母表与服务器/enroll 一致)。 */
    private static final java.util.regex.Pattern VERIFY_WHISPER_PATTERN =
            java.util.regex.Pattern.compile("正在校验服务器\\s+(bot[1-4])\\s+([A-HJ-NP-Z2-9]{8})");
    /** 回传最小间隔与同码去重窗:防他人伪造同格式消息连带轰击服务器(节流时仍吞掉,只是不回传)。 */
    private static final long ECHO_MIN_INTERVAL_MS = 2_000L;
    private static final long ECHO_DEDUP_MS = 30_000L;

    /** 签名 canonical:与服务端 signSession 逐字对齐。 */
    static String canonical(JsonObject envelope, String kid) {
        return SIG_DOMAIN + kid + "|" + envelope.get("v").getAsInt() + "|" + envelope.get("ts").getAsLong()
                + "|" + envelope.get("iv").getAsString() + "|" + envelope.get("ct").getAsString();
    }

    private static boolean verifySignature(PublicKey pub, JsonObject envelope, String sigB64) {
        return verifySigned(pub, envelope, sigB64, FastArrivalKeyManager.currentKid());
    }

    /** 包级可见:便于测试用固定 kid 与自造密钥对验证 canonical 格式与验签路径。 */
    static boolean verifySigned(PublicKey pub, JsonObject envelope, String sigB64, String kid) {
        try {
            if (!envelope.has("v") || !envelope.has("ts") || !envelope.has("iv") || !envelope.has("ct")) {
                return false;
            }
            Signature sig = Signature.getInstance("Ed25519");
            sig.initVerify(pub);
            sig.update(canonical(envelope, kid).getBytes(StandardCharsets.UTF_8));
            return sig.verify(B64URL.decode(sigB64));
        } catch (Exception e) {
            return false;
        }
    }

    private static PublicKey publicKey() {
        Object state = publicKeyState;
        if (state instanceof PublicKey pk) {
            return pk;
        }
        if (state != null) {
            return null; // 已尝试且不可用
        }
        synchronized (SecureSession.class) {
            if (publicKeyState instanceof PublicKey pk) {
                return pk;
            }
            if (publicKeyState != null) {
                return null;
            }
            try {
                String b64 = readTrustedPublicKeyText(null);
                if (b64 == null || b64.isBlank()) {
                    publicKeyState = "缺资源";
                    System.out.println("[Oleda][session] 未内置服务端公钥("
                            + PUBKEY_RESOURCE + "),拒绝服务器会话");
                    return null;
                }
                Optional<PublicKey> parsed = decodeTrustedPublicKey(b64);
                if (parsed.isEmpty()) {
                    publicKeyState = "解析失败";
                    System.out.println("[Oleda][session] 服务端公钥解析失败,拒绝服务器会话");
                    return null;
                }
                PublicKey pk = parsed.get();
                publicKeyState = pk;
                return pk;
            } catch (Exception e) {
                publicKeyState = "解析失败";
                System.out.println("[Oleda][session] 服务端公钥解析失败,拒绝服务器会话: " + e);
                return null;
            }
        }
    }

    /**
     * External config files are deliberately ignored. Path is retained as an
     * explicit non-trust input so regression tests can prove it is ignored.
     */
    static String readTrustedPublicKeyText(Path ignoredExternalPath) {
        try (var in = SecureSession.class.getResourceAsStream(PUBKEY_RESOURCE)) {
            if (in == null) {
                return null;
            }
            return firstDataLine(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    static Optional<PublicKey> decodeTrustedPublicKey(String b64) {
        if (b64 == null || b64.isBlank()) {
            return Optional.empty();
        }
        try {
            PublicKey key = KeyFactory.getInstance("Ed25519")
                    .generatePublic(new X509EncodedKeySpec(B64.decode(b64.trim())));
            return Optional.of(key);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** 跳过空行与 # 注释,取第一行有效 base64。 */
    private static String firstDataLine(String text) {
        for (String line : text.split("\\R")) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("#")) {
                return t;
            }
        }
        return null;
    }

    private static String extractError(String body) {
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            if (o.has("error")) {
                return o.get("error").getAsString();
            }
        } catch (RuntimeException ignored) {
        }
        return "denied";
    }

    private static void zero(byte[] b) {
        if (b != null) {
            Arrays.fill(b, (byte) 0);
        }
    }

    /** 保留给测试:设置 bot 名单(正常由密钥包下发)。 */
    static void setBotNamesForTest(String[] names) {
        verifyBotNames = names == null ? new String[0] : names.clone();
    }

    /** 保留给测试:直接注入会话(不走网络)。 */
    static void applyForTest(byte[] key, int ver, long lease, FlightParams params) {
        dataKey = key;
        dataKeyVer = ver;
        leaseUntil = lease;
        FlightParams.applyServerParameters(params);
    }

    static synchronized void applyReleaseKeyForTest(byte[] key, String version, String digest) {
        byte[] old = releaseKey;
        releaseKey = key == null ? null : key.clone();
        releaseKeyVersion = version == null ? "" : version;
        releaseKeyDigest = digest == null ? "" : digest;
        releaseDelta = null;
        if (old != null) Arrays.fill(old, (byte) 0);
    }
}
