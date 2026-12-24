package cn.oleda.find.town;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.google.gson.JsonObject;

import cn.oleda.find.FastArrivalCrypto;
import cn.oleda.find.FastArrivalKeyManager;
import cn.oleda.find.FindConfig;
import cn.oleda.find.OledaFind;
import net.minecraft.client.Minecraft;

/**
 * 小镇传送点云端上报（2026-09-24）。
 *
 * <p>与快速到达同一条身份链：玩家动态密钥 kid + AES-256-GCM/HMAC 信封，AAD 绑路径
 * （见 {@code fastArrivalRoutes.ts} 的 {@code /v1/fast-arrivals/town-points/report}）。
 * 只上报、不解析业务应答（成功 = HTTP 200；失败交给调用方退避重试）。
 */
public final class TownApi {

    private static final HttpClient HTTP = cn.oleda.find.ApiHttp.primary();
    private static final String REPORT_PATH = "/v1/fast-arrivals/town-points/report";
    private static final String REPORT_AAD = "POST /v1/fast-arrivals/town-points/report";
    private static final long TIMEOUT_MS = 15_000L;

    private TownApi() {}

    /**
     * 上报一条小镇传送点。回调在主线程调用（true = 已入库）。
     * 前置不满足（未绑定密钥/无玩家）直接回调 false。
     */
    public static void report(String kind, String town, String name,
                              double x, double y, double z, String dimension,
                              Consumer<Boolean> done) {
        Minecraft mc = Minecraft.getInstance();
        FindConfig cfg = OledaFind.config();
        if (mc == null || mc.player == null || cfg == null || !FastArrivalKeyManager.isReady()) {
            done.accept(false);
            return;
        }
        String player = mc.player.getName().getString();
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        if (!"home".equals(kind)) {
            plain.addProperty("town", town == null ? "" : town);
        }
        plain.addProperty("kind", kind);
        if (name != null && !name.isEmpty()) {
            plain.addProperty("name", name);
        }
        plain.addProperty("x", x);
        plain.addProperty("y", y);
        plain.addProperty("z", z);
        plain.addProperty("dimension", dimension == null ? "" : dimension);
        HttpRequest request;
        try {
            JsonObject body = FastArrivalCrypto.seal(plain, FastArrivalKeyManager.currentKey(), REPORT_AAD);
            body.addProperty("kid", FastArrivalKeyManager.currentKid());
            request = HttpRequest.newBuilder(URI.create(cfg.fastArrivalApiUrl + REPORT_PATH))
                    .timeout(Duration.ofMillis(TIMEOUT_MS))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
        } catch (Exception e) {
            System.out.println("[Oleda][town] 上报请求构造失败: " + e);
            done.accept(false);
            return;
        }
        HTTP.sendAsync(request, cn.oleda.find.ApiHttp.jsonBodyHandler()).whenComplete((response, error) -> {
            boolean ok = error == null && response != null && response.statusCode() == 200;
            if (!ok) {
                System.out.println("[Oleda][town] 上报未成功: "
                        + (error != null ? error.getMessage() : ("HTTP " + (response == null ? "?" : response.statusCode()))));
            }
            mc.execute(() -> done.accept(ok));
        });
    }

    /** 中继传送的应答。 */
    public record RelayResult(boolean ok, String text, String botId,
                              boolean confirmedRejection, boolean retryable) {
        public RelayResult(boolean ok, String text, String botId) { this(ok, text, botId, false); }
        public RelayResult(boolean ok, String text, String botId, boolean confirmedRejection) {
            this(ok, text, botId, confirmedRejection, false);
        }
    }

    private static final String RELAY_PATH = "/v1/fast-arrivals/town-points/relay";
    private static final String RELAY_AAD = "POST /v1/fast-arrivals/town-points/relay";
    // Permit is idempotent. Falling back sooner only avoids a lost-whisper stall;
    // a duplicate claim reuses the same in-flight dispatch and cannot double-send.
    private static final long RELAY_WHISPER_FALLBACK_MS = 650L;
    private static final long RELAY_WHISPER_REDUNDANCY_MS = 120L;
    private static final int RELAY_WHISPER_MAX_BOTS = 4;
    private static final int MAX_TRANSIENT_CLAIM_RETRIES = 2;
    private static final SecureRandom RELAY_RANDOM = new SecureRandom();
    private static final Base64.Encoder RELAY_B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Map<String, PendingRelay> PENDING_RELAYS = new ConcurrentHashMap<>();
    private static final String ENCLOSURE_PATH = "/v1/fast-arrivals/town-points/enclosure-report";
    private static final String ENCLOSURE_AAD = "POST /v1/fast-arrivals/town-points/enclosure-report";

    private static final class PendingRelay {
        final String permit;
        final String nonce;
        final String pointKey;
        final String player;
        final double targetX;
        final double targetZ;
        final String targetDimension;
        final double originX;
        final double originZ;
        final String originDimension;
        final Consumer<RelayResult> done;
        final AtomicBoolean finished = new AtomicBoolean();
        boolean transportResolved;
        int transientRetries;

        PendingRelay(String permit, String nonce, String pointKey, String player,
                     double targetX, double targetZ, String targetDimension,
                     double originX, double originZ, String originDimension,
                     Consumer<RelayResult> done) {
            this.permit = permit;
            this.nonce = nonce;
            this.pointKey = pointKey;
            this.player = player;
            this.targetX = targetX;
            this.targetZ = targetZ;
            this.targetDimension = targetDimension;
            this.originX = originX;
            this.originZ = originZ;
            this.originDimension = originDimension;
            this.done = done;
        }
    }

    /**
     * 中继传送（2026-09-25）：请服务端派**该点位所属组**的 bot 先传送到 pointKey，
     * 再 {@code /tpahere} 把玩家拉过去。
     *
     * <p>用途（用户口径）：玩家是椰汁橙的，但发现潮汐亭的某个 phome 离目标更近 ——
     * 自己敲不动那一组的名字，就让那一组的 bot 去敲。
     *
     * <p>回调在主线程调用。前置不满足（未绑定密钥/无玩家）直接回调 ok=false。
     */
    public static void relay(String pointKey, double targetX, double targetZ, String dimension, Consumer<RelayResult> done) {
        Minecraft mc = Minecraft.getInstance();
        FindConfig cfg = OledaFind.config();
        if (mc == null || mc.player == null || cfg == null || !FastArrivalKeyManager.isReady()) {
            done.accept(new RelayResult(false, "未绑定密钥", null));
            return;
        }
        Permit permit = new Permit(randomRelayToken(12), randomRelayToken(8));
        String originDimension = mc.level == null
                ? "" : mc.level.dimension().identifier().toString();
        startRelayWhisper(mc, cfg, pointKey, targetX, targetZ, dimension,
                mc.player.getX(), mc.player.getZ(), originDimension, permit, done);
    }

    /** Hide both directions before Minecraft records or displays a relay-protocol whisper. */
    public static boolean consumeRelayWhisper(String text) {
        if (!RelayWhisperProtocol.isAck(text)) {
            return RelayWhisperProtocol.isRequest(text);
        }
        Minecraft mc = Minecraft.getInstance();
        String key = FastArrivalKeyManager.currentKey();
        String player = mc != null && mc.player != null ? mc.player.getName().getString() : null;
        RelayWhisperProtocol.Ack ack = RelayWhisperProtocol.openAck(player, key, text);
        if (ack == null) return true;
        PendingRelay pending = PENDING_RELAYS.get(ack.permit());
        if (pending == null || !pending.nonce.equals(ack.nonce())
                || player == null || !player.equals(pending.player)) {
            return true;
        }
        pending.transportResolved = true;
        if (ack.retryable()) {
            retryPendingClaim(Minecraft.getInstance(), pending);
        } else {
            finishRelay(pending, new RelayResult(ack.ok(),
                    ack.ok() ? "已派人处理中继请求" : "中继请求未获服务端批准",
                    ack.botId().isBlank() ? null : ack.botId(), !ack.ok(), false));
        }
        return true;
    }

    private record Permit(String id, String nonce) {
    }

    private static void startRelayWhisper(Minecraft mc, FindConfig cfg, String pointKey,
                                          double targetX, double targetZ, String targetDimension,
                                          double originX, double originZ, String originDimension,
                                          Permit permit, Consumer<RelayResult> done) {
        if (mc.player == null || !FastArrivalKeyManager.isReady()) {
            done.accept(new RelayResult(false, "玩家或密钥已失效", null));
            return;
        }
        String player = mc.player.getName().getString();
        List<String> botNames = selectRelayBotNames();
        PendingRelay pending = new PendingRelay(
                permit.id(), permit.nonce(), pointKey, player,
                targetX, targetZ, targetDimension, originX, originZ, originDimension, done);
        PENDING_RELAYS.put(permit.id(), pending);
        String wire;
        try {
            wire = RelayWhisperProtocol.buildDirectRequest(
                    player, FastArrivalKeyManager.currentKey(), permit.id(), permit.nonce(),
                    pointKey, targetX, targetZ, targetDimension,
                    originX, originZ, originDimension);
        } catch (RuntimeException error) {
            PENDING_RELAYS.remove(permit.id(), pending);
            relayDirect(mc, cfg, pointKey, targetX, targetZ, targetDimension, done);
            return;
        }
        if (botNames.isEmpty()) {
            PENDING_RELAYS.remove(permit.id(), pending);
            relayDirect(mc, cfg, pointKey, targetX, targetZ, targetDimension, done);
            return;
        }
        long startedAt = System.currentTimeMillis();
        try {
            mc.player.connection.sendCommand("msg " + botNames.get(0) + " " + wire);
        } catch (RuntimeException error) {
            PENDING_RELAYS.remove(permit.id(), pending);
            relayDirect(mc, cfg, pointKey, targetX, targetZ, targetDimension, done);
            return;
        }
        for (int i = 1; i < botNames.size(); i++) {
            String relayBot = botNames.get(i);
            long delayMs = RELAY_WHISPER_REDUNDANCY_MS * i;
            CompletableFuture.delayedExecutor(delayMs, TimeUnit.MILLISECONDS)
                    .execute(() -> mc.execute(() -> {
                        if (!pending.finished.get() && PENDING_RELAYS.get(permit.id()) == pending) {
                            try {
                                mc.player.connection.sendCommand("msg " + relayBot + " " + wire);
                            } catch (RuntimeException ignored) {
                                // The idempotent HTTP fallback below remains available.
                            }
                        }
                    }));
        }
        CompletableFuture.delayedExecutor(RELAY_WHISPER_FALLBACK_MS, TimeUnit.MILLISECONDS)
                .execute(() -> mc.execute(() -> {
                    if (!pending.finished.get() && !pending.transportResolved
                            && PENDING_RELAYS.get(permit.id()) == pending) {
                        System.out.println("[Oleda][town] 中继私信 " + (System.currentTimeMillis() - startedAt)
                                + "ms 未确认，启用加密 HTTP 兜底");
                        relayDirectIdempotent(mc, cfg, pending);
                    }
                }));
    }

    private static List<String> selectRelayBotNames() {
        return TownPoints.bots().stream()
                .filter(TownPoints.BotInfo::online)
                .filter(bot -> bot.name() != null && bot.name().toLowerCase(java.util.Locale.ROOT)
                        .startsWith("olelank"))
                .sorted(java.util.Comparator.comparingInt(bot ->
                        "idle".equalsIgnoreCase(bot.status()) ? 0 : 1))
                .map(TownPoints.BotInfo::name)
                .distinct()
                .limit(RELAY_WHISPER_MAX_BOTS)
                .toList();
    }

    private static String randomRelayToken(int bytes) {
        byte[] token = new byte[bytes];
        RELAY_RANDOM.nextBytes(token);
        return RELAY_B64.encodeToString(token);
    }

    /** Retry a transient busy/locked relay using the same short-lived permit. */
    private static void retryPendingClaim(Minecraft mc, PendingRelay pending) {
        if (pending.finished.get() || PENDING_RELAYS.get(pending.permit) != pending) return;
        if (pending.transientRetries >= MAX_TRANSIENT_CLAIM_RETRIES) {
            finishRelay(pending, new RelayResult(false, "中继暂时繁忙，请稍后重试",
                    null, false, true));
            return;
        }
        pending.transientRetries++;
        long delayMs = 450L * (1L << (pending.transientRetries - 1));
        CompletableFuture.delayedExecutor(delayMs, TimeUnit.MILLISECONDS).execute(() ->
                mc.execute(() -> {
                    if (pending.finished.get() || PENDING_RELAYS.get(pending.permit) != pending) return;
                    FindConfig cfg = OledaFind.config();
                    if (cfg == null || mc.player == null || !FastArrivalKeyManager.isReady()) {
                        finishRelay(pending, new RelayResult(false, "玩家或密钥已失效", null));
                        return;
                    }
                    relayDirectIdempotent(mc, cfg, pending);
                }));
    }

    private static void finishRelay(PendingRelay pending, RelayResult result) {
        if (!pending.finished.compareAndSet(false, true)) return;
        PENDING_RELAYS.remove(pending.permit, pending);
        Minecraft.getInstance().execute(() -> pending.done.accept(result));
    }

    private static void relayDirectIdempotent(Minecraft mc, FindConfig cfg, PendingRelay pending) {
        JsonObject plain = new JsonObject();
        plain.addProperty("player", mc.player != null ? mc.player.getName().getString() : "");
        plain.addProperty("pointKey", pending.pointKey);
        plain.addProperty("clientRequestId", pending.permit);
        plain.addProperty("nonce", pending.nonce);
        plain.addProperty("targetX", pending.targetX);
        plain.addProperty("targetZ", pending.targetZ);
        plain.addProperty("targetDimension", pending.targetDimension);
        plain.addProperty("originX", pending.originX);
        plain.addProperty("originZ", pending.originZ);
        plain.addProperty("originDimension", pending.originDimension);
        HttpRequest request;
        try {
            JsonObject body = FastArrivalCrypto.seal(
                    plain, FastArrivalKeyManager.currentKey(), RELAY_AAD);
            body.addProperty("kid", FastArrivalKeyManager.currentKid());
            request = HttpRequest.newBuilder(URI.create(cfg.fastArrivalApiUrl + RELAY_PATH))
                    .timeout(Duration.ofMillis(TIMEOUT_MS))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
        } catch (Exception error) {
            finishRelay(pending, new RelayResult(false, "中继请求构造失败", null));
            return;
        }
        HTTP.sendAsync(request, cn.oleda.find.ApiHttp.jsonBodyHandler()).whenComplete((response, error) -> {
            RelayResult result = parseRelayResult(response, error, "中继请求失败");
            if (result.retryable()) {
                retryPendingClaim(mc, pending);
            } else {
                finishRelay(pending, result);
            }
        });
    }

    private static void relayDirect(Minecraft mc, FindConfig cfg, String pointKey,
                                    double targetX, double targetZ, String dimension,
                                    Consumer<RelayResult> done) {
        JsonObject plain = new JsonObject();
        plain.addProperty("player", mc.player.getName().getString());
        plain.addProperty("pointKey", pointKey == null ? "" : pointKey);
        plain.addProperty("targetX", targetX);
        plain.addProperty("targetZ", targetZ);
        plain.addProperty("targetDimension", dimension);
        HttpRequest request;
        try {
            JsonObject body = FastArrivalCrypto.seal(plain, FastArrivalKeyManager.currentKey(), RELAY_AAD);
            body.addProperty("kid", FastArrivalKeyManager.currentKid());
            request = HttpRequest.newBuilder(URI.create(cfg.fastArrivalApiUrl + RELAY_PATH))
                    .timeout(Duration.ofMillis(TIMEOUT_MS))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
        } catch (Exception e) {
            done.accept(new RelayResult(false, "请求构造失败", null));
            return;
        }
        HTTP.sendAsync(request, cn.oleda.find.ApiHttp.jsonBodyHandler()).whenComplete((response, error) -> {
            RelayResult r = parseRelayResult(response, error, "中继请求失败");
            mc.execute(() -> done.accept(r));
        });
    }

    private static RelayResult parseRelayResult(HttpResponse<String> response, Throwable error,
                                                String fallbackText) {
        RelayResult result = new RelayResult(false, fallbackText, null);
        if (error == null && response != null && response.statusCode() == 200) {
            try {
                JsonObject envelope = com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject();
                JsonObject json = FastArrivalCrypto.open(
                        envelope, FastArrivalKeyManager.currentKey(), "resp");
                RelayResult parsed = parseRelayPayload(json);
                if (parsed != null) result = parsed;
            } catch (Exception parseError) {
                System.out.println("[Oleda][town] 中继应答解析失败: " + parseError.getMessage());
            }
        } else {
            System.out.println("[Oleda][town] 中继请求未成功: "
                    + (error != null ? error.getMessage()
                    : ("HTTP " + (response == null ? "?" : response.statusCode()))));
        }
        return result;
    }

    static RelayResult parseRelayPayload(JsonObject json) {
        if (json == null || !json.has("ok")) return null;
        boolean ok = json.get("ok").getAsBoolean();
        String text = json.has("text") ? json.get("text").getAsString() : "";
        String botId = json.has("botId") && !json.get("botId").isJsonNull()
                ? json.get("botId").getAsString() : null;
        boolean retryable = !ok && json.has("retryable")
                && json.get("retryable").getAsBoolean();
        return new RelayResult(ok, text, botId, !ok && !retryable, retryable);
    }

    /** Report a client-proven enclosed third-party phome. */
    public static void reportEnclosure(TownPoints.ClosedTownPoint item, Consumer<Boolean> done) {
        Minecraft mc = Minecraft.getInstance();
        FindConfig cfg = OledaFind.config();
        if (mc == null || mc.player == null || cfg == null || !FastArrivalKeyManager.isReady()) {
            done.accept(false);
            return;
        }
        JsonObject plain = new JsonObject();
        plain.addProperty("player", mc.player.getName().getString());
        plain.addProperty("kind", item.kind());
        plain.addProperty("name", item.name());
        if (!item.pointKey().isEmpty()) plain.addProperty("pointKey", item.pointKey());
        plain.addProperty("command", item.command());
        plain.addProperty("x", item.x());
        plain.addProperty("y", item.y());
        plain.addProperty("z", item.z());
        plain.addProperty("dimension", item.dimension());
        plain.addProperty("at", item.at());
        HttpRequest request;
        try {
            JsonObject body = FastArrivalCrypto.seal(plain, FastArrivalKeyManager.currentKey(), ENCLOSURE_AAD);
            body.addProperty("kid", FastArrivalKeyManager.currentKid());
            request = HttpRequest.newBuilder(URI.create(cfg.fastArrivalApiUrl + ENCLOSURE_PATH))
                    .timeout(Duration.ofMillis(TIMEOUT_MS))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
        } catch (Exception e) {
            System.out.println("[Oleda][town] 上报请求构造失败: " + e);
            done.accept(false);
            return;
        }
        HTTP.sendAsync(request, cn.oleda.find.ApiHttp.jsonBodyHandler()).whenComplete((response, error) -> {
            boolean ok = error == null && response != null && response.statusCode() == 200;
            if (!ok) {
                System.out.println("[Oleda][town] 封闭上报未成功: "
                        + (error != null ? error.getMessage() : ("HTTP " + (response == null ? "?" : response.statusCode()))));
            }
            mc.execute(() -> done.accept(ok));
        });
    }
}
