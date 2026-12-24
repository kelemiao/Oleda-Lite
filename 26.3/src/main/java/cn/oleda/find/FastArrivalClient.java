package cn.oleda.find;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.context.CommandContext;

import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/** Client-side TP interception and non-blocking request submission. */
public final class FastArrivalClient {
    private static final HttpClient HTTP = cn.oleda.find.ApiHttp.primary();
    private static final AtomicReference<String> currentRequestId = new AtomicReference<>();
    private static volatile String currentStatus = "";
    private static volatile float currentProgress;
    private static volatile double currentTotalDistance;
    private static volatile double currentRemainingDistance;
    private static volatile double currentSpeed;
    private static volatile int currentQueuePosition;
    private static volatile double currentEtaSeconds = -1.0;
    private static volatile long lastPollAt;
    /** 最近一次见到的记录 updatedAt(长轮询增量基线);新单置 0 使首轮立即返回。 */
    private static volatile long lastSeenUpdatedAt;
    private static volatile boolean registered;
    private static volatile String currentPhase = "";
    private static volatile String currentActivity = "";
    private static volatile String currentBotId = "";
    private static volatile String currentBotUsername = "";
    private static volatile String currentSource = "";
    /** True only when this request originated from a player-entered command. */
    private static volatile boolean currentCommandFeedback;
    private static volatile double currentTargetX;
    private static volatile double currentTargetZ;
    private static volatile String autoAcceptedRequestId = "";
    private static volatile long lastParseWarnAt;
    // 只有实际网络异常才预约一次 create 重试；self 确认后所有 create 回调失效。
    private static volatile JsonObject pendingCreateRetryBody;
    private static final FastArrivalCreateTracker CREATE = new FastArrivalCreateTracker();
    /** 提交代际号:每次 submit 递增。self 通道轮询的响应先校验代际,迟到旧响应不得污染新单。 */
    private static final java.util.concurrent.atomic.AtomicInteger submitGeneration =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 已提示过终态消息的 requestId:failed/expired 只弹一次聊天提示。 */
    private static volatile String terminalNotifiedId = "";
    private static String manualConfirmationNotifiedId = "";
    // ── 被动接收通道(mod 只当下单器+进度显示器,状态由服务端按玩家推送) ──
    /** self 长轮询通道开关:submit 后开启;终态/无单宽限期过后关闭,转入低频发现。 */
    private static volatile boolean channelActive;
    /** 空扫宽限截止:通道开启后这么久仍无单则关闭,等下一个发现周期。 */
    private static volatile long channelGraceUntil;
    /** 下一次低频发现(认领重登录孤儿/丢失 create 应答的孤儿单)的时刻。 */
    private static volatile long nextDiscoveryAt;
    private static volatile boolean pendingServerTaskHint;
    private static volatile long lastServerTaskHintAt;
    /** 最近一单的 id:防止周期性发现把已提示过终态的同一订单反复认领、重复弹消息。 */
    private static volatile String lastSeenRequestId = "";
    /** tick 线程私有:上一 tick 是否在世界中(进世界沿触发认领发现)。 */
    private static boolean wasInWorld;
    private static final long CHANNEL_GRACE_MS = 120_000L;
    private static final long DISCOVERY_PERIOD_MS = 120_000L;
    /** 最近一次自动同意的 tpa 消息摘要，防止重复同意。 */
    private static volatile String lastAutoAcceptedTpaHash = "";
    /**
     * 自动同意武装窗口（ms 时刻；0=未武装）。
     *
     * <p>服务端「到达→等同意」是<b>先推 awaiting_accept、再让 bot 发 /tpahere</b>
     * （状态经 400ms 长轮询先到；bot 的 inbox 轮询约 1s 后才把邀请打进聊天栏）。
     * 决策（decide accept）一发生本地状态立刻变 accepted，原来的 isActiveRequest 门
     * 会把随后到达的邀请一起挡掉——默认配置下玩家根本不会被传送（2026-09-21 双侧核对抓出）。
     * 因此 decide(accept) 时武装一个窗口：窗口内来自当前执行 bot 的 tpa 请求照常走
     * onGameMessage 自动 /tpaccept；decide(reject)/退出世界即解除。窗口取服务端同意窗口（60s）。
     */
    private static volatile long autoAcceptArmedUntil;

    /** 中继请求在途时缓存聊天，防止邀请先于 HTTP 回调到达而丢失。 */
    private static final RelayAcceptGate RELAY_ACCEPT_GATE = new RelayAcceptGate();
    private static final RelayChatFilter RELAY_CHAT_FILTER = new RelayChatFilter();

    /** 在发出中继 HTTP 请求前布防，允许 TPA 邀请先于回调进入缓存。 */
    public static long beginRelayAccept(long windowMs) {
        long now = System.currentTimeMillis();
        RELAY_CHAT_FILTER.begin(now, windowMs);
        return RELAY_ACCEPT_GATE.begin(now, windowMs);
    }

    /** Arm only the display filter for a direct auto-transit (/home, /phome, /ts). */
    public static void beginTransitChatFilter(long windowMs) {
        RELAY_CHAT_FILTER.begin(System.currentTimeMillis(), windowMs);
    }

    /**
     * 武装中继自动同意：本地飞行发出中继请求、服务端受理后调用。
     *
     * @param botUsername 执行中继的 bot 游戏内名（来自云端快照；空串 = 不武装，退回玩家手动同意）
     * @param windowMs    窗口时长（与 PRE_TRANSIT 的中继等待上限一致）
     */
    public static boolean armRelayAccept(long token, String botUsername, long windowMs) {
        long now = System.currentTimeMillis();
        if (!RELAY_ACCEPT_GATE.arm(token, now, botUsername, windowMs)) return false;
        for (String message : RELAY_ACCEPT_GATE.drainPending(now,
                FastArrivalClient::looksLikeTpaRequestToMe)) {
            if (tryRelayAccept(message)) break;
        }
        return true;
    }

    /** Arm every online OLELA bot before the whisper leaves, so the invite never waits for the ack. */
    public static boolean armRelayAcceptAny(long token, Collection<String> botUsernames, long windowMs) {
        long now = System.currentTimeMillis();
        if (!RELAY_ACCEPT_GATE.armAny(token, now, botUsernames, windowMs)) return false;
        for (String message : RELAY_ACCEPT_GATE.drainPending(now,
                FastArrivalClient::looksLikeTpaRequestToMe)) {
            if (tryRelayAccept(message)) break;
        }
        return true;
    }

    /** 中继请求失败、超时或飞行流程结束时清空待决邀请；显示过滤窗口独立保留。 */
    public static void cancelRelayAccept() {
        RELAY_ACCEPT_GATE.clear();
    }

    /** Clear the display filter on a full flight/session reset, not on landing. */
    public static void clearTransitChatFilter() {
        RELAY_CHAT_FILTER.clear();
    }

    /** 中继邀请到了就替玩家 /tpaccept；返回 true = 本条消息已被中继消费。 */
    private static boolean tryRelayAccept(String text) {
        long now = System.currentTimeMillis();
        if (!RELAY_ACCEPT_GATE.isArmed(now)) return false;
        String botName = matchingRelayBot(text, RELAY_ACCEPT_GATE.botNames());
        if (botName.isBlank()) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) return false;
        RELAY_ACCEPT_GATE.consume(); // 一次中继只同意一次
        RELAY_CHAT_FILTER.accepted(now, botName);
        mc.player.connection.sendCommand("tpaccept");
        // 同意已发出这一刻要把两件事告诉下游（用户口径 2026-09-26：明明已经同意了，
        // HUD 还挂着「中继传送中… 等 /tpahere」，一直挂到玩家真的落地都没变）：
        //  ① 状态行推进 —— 这是**唯一**知道「同意已发出」的地方，没有任何别的回调；
        //  ② 布防落点抓取 —— 中继走的是别组 bot 的 /tpahere，不是 /home·/phome·/ts，
        //     不补这一下 TownCommandWatcher 永远抓不到落地，PRE_TRANSIT 只能干等满 45s 超时。
        cn.oleda.find.town.TownCommandWatcher.armRelay();
        cn.oleda.find.localflight.LocalFlightManager.onRelayAccepted(botName);
        System.out.println("[Oleda][flight] 中继传送: 已自动 /tpaccept " + botName);
        return true;
    }
    private static final long AUTO_ACCEPT_ARM_MS = 60_000L;

    private FastArrivalClient() {
    }

    /**
     * 快速到达可用（bot 服务 或 本地飞行任一开启）时，允许绕过 Xaero 地图
     * “生存模式不能传送到未探索区域”的限制（视同创造模式），使黑区也能点击传送；
     * 都关闭时保持 Xaero 原版行为。
     */
    public static boolean canBypassTeleportSurvivalGate() {
        FindConfig config = OledaFind.config();
        return cn.oleda.find.onboarding.ClientAccess.ready()
                && config != null && (config.fastArrivalEnabled || config.fastArrivalLocalRun);
    }

    public static void register() {
        if (registered) return;
        registered = true;
        ClientSendMessageEvents.ALLOW_COMMAND.register(FastArrivalClient::allowCommand);
        // 会话校验私信(「正在校验服务器 botN XXXXXXXX」):两条聊天通道都拦——
        // GAME=系统聊天(本服私聊现走这条),CHAT=玩家/伪装聊天(私聊插件行为变化时的兜底)。
        // 是校验私信 → 交给 SecureSession 回传 → 返回 false 吞掉(不显示、不进聊天记录)。
        ClientReceiveMessageEvents.ALLOW_GAME.register(FastArrivalClient::allowGameMessage);
        ClientReceiveMessageEvents.ALLOW_CHAT.register(FastArrivalClient::allowChatMessage);
        registerCommands();
    }

    /**
     * ALLOW_GAME 最早拦截(系统聊天):服务器会话校验私信交给 SecureSession 回传并吞掉不显示;
     * 其余消息一律放行。mod 对校验内容不做任何判断(校验全在服务器)。
     */
    static boolean allowGameMessage(Component message, boolean overlay) {
        if (overlay || message == null) {
            return true;
        }
        String text = message.getString();
        if (cn.oleda.find.town.TownApi.consumeRelayWhisper(text)) return false;
        if (cn.oleda.find.secure.SecureSession.onClientSignalWhisper(text, null)) return false;
        if (cn.oleda.find.secure.SecureSession.onVerifyWhisper(text)) return false;
        if (FastArrivalKeyManager.isEnrollWhisper(text)) {
            FastArrivalKeyManager.onChatMessage(text);
            return false;
        }
        // Read system messages before display filtering: a hidden invite still belongs to its relay.
        onGameMessage(message, false);
        if (RELAY_CHAT_FILTER.suppress(text, System.currentTimeMillis())) return false;
        return true;
    }

    /** ALLOW_CHAT(玩家/伪装聊天通道的兜底):同内容识别,发送者取 GameProfile 名。 */
    static boolean allowChatMessage(Component message, net.minecraft.network.chat.PlayerChatMessage signedMessage,
            com.mojang.authlib.GameProfile sender, net.minecraft.network.chat.ChatType.Bound bound,
            java.time.Instant receptionTimestamp) {
        if (message == null) {
            return true;
        }
        String text = message.getString();
        if (cn.oleda.find.town.TownApi.consumeRelayWhisper(text)) return false;
        if (cn.oleda.find.secure.SecureSession.onClientSignalWhisper(text, sender != null ? sender.name() : null)) {
            return false;
        }
        if (cn.oleda.find.secure.SecureSession.onVerifyWhisper(text, sender != null ? sender.name() : null)) {
            return false;
        }
        if (FastArrivalKeyManager.isEnrollWhisper(text)) {
            FastArrivalKeyManager.onChatMessage(text);
            return false;
        }
        onGameMessage(message, false);
        if (RELAY_CHAT_FILTER.suppress(text, System.currentTimeMillis())) return false;
        return true;
    }

    /**
     * 聊天监听：bot 在移动中发出“玩家跳板”/tpa 申请（bot 想传送到玩家身边）时，
     * 若快速到达开关与自动同意都开启，且消息确实是当前执行 bot 发来的 tpa 请求，
     * 则自动 /tpaccept（与到达后的 /tpahere 自动同意语义一致）。
     */
    static void onGameMessage(Component message, boolean overlay) {
        if (overlay) return;
        if (message == null) return;
        String text = message.getString();
        // 中继传送（2026-09-25）：本地飞行自己发起的接力 —— bot 先传送到点位，再 /tpahere 我们。
        // 这条**不受 fastArrivalEnabled 门控**（那条开关管的是「bot 代飞」，本地飞行玩家没开它），
        // 但同样要替玩家点同意：整趟飞行都在黑幕后面，玩家根本看不到那条邀请。
        if (tryRelayAccept(text)) return;
        // HTTP 回调可能还没返回：先缓存候选，armRelayAccept 会按 bot 用户名精确重放。
        long now = System.currentTimeMillis();
        if (RELAY_ACCEPT_GATE.isWaiting(now) && looksLikeTpaRequestText(text)) {
            RELAY_ACCEPT_GATE.buffer(now, text);
            return;
        }
        // 动态密钥绑定码:bot 游戏内私聊送达,任何状态下都先让 KeyManager 抓一次
        FastArrivalKeyManager.onChatMessage(text);
        // 本地飞行补给:tpa 申请/修装备完成提示监听
        cn.oleda.find.localflight.LocalFlightManager.onChatMessage(text);
        String botName = currentBotUsername;
        FindConfig config = OledaFind.config();
        if (config == null || !config.fastArrivalEnabled || !config.fastArrivalAutoAccept) return;
        if (botName == null || botName.isBlank()) return;
        // 门 = 「单还在跑」或「刚同意过、等 bot 的 /tpahere 邀请到达」（后者见 autoAcceptArmedUntil）
        if (!isActiveRequest() && System.currentTimeMillis() >= autoAcceptArmedUntil) return;
        if (!looksLikeTpaRequestToMe(text, botName)) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return; // 玩家不存在时不要消耗去重标记,否则下一次相同 tpa 会被吞掉
        if (!claimOrdinaryInvite(text, botName)) return;
        mc.player.connection.sendCommand("tpaccept");
        System.out.println("[Oleda][flight] 已自动 /tpaccept " + botName);
    }

    /** Deduplicate only within one order; the same bot sends identical text on later orders. */
    private static boolean claimOrdinaryInvite(String text, String botName) {
        String hash = Integer.toHexString((lastSeenRequestId + "|" + text + "|" + botName).hashCode());
        if (hash.equals(lastAutoAcceptedTpaHash)) return false;
        lastAutoAcceptedTpaHash = hash;
        return true;
    }

    /**
     * 2026-12-09 TSL changed the action invitation from
     * {@code X 请求你传送到他的位置} to {@code X 邀你传送到对方身边}.
     * Successful actions are also echoed as "已邀请 / 已请求 / 已接受 /
     * 已传送到 / 已取消"; those receipts must never trigger another accept.
     */
    private static final java.util.regex.Pattern TPA_RECEIPT_RE = java.util.regex.Pattern.compile(
            "^(?:已(?:邀请|请求|接受|拒绝|取消|收到|同意|传送|回|到达|向|自动)"
            + "|You\\s+(?:have\\s+)?(?:requested|invited|accepted|teleported|denied|cancelled)\\b)",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.regex.Pattern TPA_INVITE_RE = java.util.regex.Pattern.compile(
            "邀你传送到(?:对方|他|她|它)?身边"
            + "|邀请你传送到(?:对方|他|她|它)?身边"
            + "|让你传送到(?:对方|他|她|它)?身边"
            + "|请求你传送到(?:对方|他|她|它|其)?(?:的)?(?:位置|身边)"
            + "|请求传送到你(?:的)?(?:位置|身边)"
            + "|请求来到你身边"
            + "|想(?:要)?(?:传送到|传送至)你(?:的)?(?:位置|身边)"
            + "|申请(?:传送到|传送至)你(?:的)?(?:位置|身边)"
            + "|has requested to teleport to you"
            + "|wants? to teleport to you"
            + "|requests? to teleport to you"
            + "|wants? you to teleport to (?:them|him|her)"
            + "|asks? you to teleport to (?:them|him|her)"
            + "|has asked you to teleport to (?:them|him|her)"
            + "|teleport request.*(?:tpaccept|accept)"
            + "|(?:type|输入|使用)\\s*/tpaccept",
            java.util.regex.Pattern.CASE_INSENSITIVE);


    private static boolean isNameChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
    }

    /** The invitation sender must be the first token (or [sender] prefix), not just mentioned in chat. */
    private static boolean startsWithTpaSender(String message, String botUsername) {
        String m = message.toLowerCase(java.util.Locale.ROOT);
        String n = botUsername.toLowerCase(java.util.Locale.ROOT).trim();
        if (n.isEmpty()) return false;
        if (m.startsWith("[" + n + "]")) return true;
        if (!m.startsWith(n)) return false;
        int end = n.length();
        return end >= m.length() || !isNameChar(m.charAt(end));
    }

    public static boolean looksLikeTpaRequestToMe(String message, String botUsername) {
        if (message == null || botUsername == null || botUsername.isBlank()) return false;
        String normalized = normalizeTpaSystemMessage(message);
        if (normalized.isBlank() || TPA_RECEIPT_RE.matcher(normalized).find()) return false;
        // 发送者必须位于消息开头（或 [名字] 前缀）。只在聊天正文提到 bot
        // 不能触发同意；同时整词判断可避免 OlelaNK 冒领 OlelaNK3 的邀请。
        if (!startsWithTpaSender(normalized, botUsername)) return false;
        return TPA_INVITE_RE.matcher(normalized).find();
    }

    static String matchingRelayBot(String message, Collection<String> botUsernames) {
        if (message == null || botUsernames == null || botUsernames.isEmpty()) return "";
        for (String botName : botUsernames) {
            if (looksLikeTpaRequestToMe(message, botName)) return botName;
        }
        return "";
    }

    private static boolean looksLikeTpaRequestText(String message) {
        if (message == null) return false;
        String normalized = normalizeTpaSystemMessage(message);
        return !normalized.isBlank()
                && !TPA_RECEIPT_RE.matcher(normalized).find()
                && TPA_INVITE_RE.matcher(normalized).find();
    }

    private static String normalizeTpaSystemMessage(String message) {
        return message
                .replaceFirst("^\\s*(?:\\[TSL\\]|≡\\s*TSL\\s*»)\\s*", "")
                .replaceFirst("^(?:✔|✓)\\s*", "")
                .trim();
    }

    private static boolean isActiveRequest() {
        return "queued".equals(currentStatus) || "moving".equals(currentStatus)
                || "received".equals(currentStatus);
    }

    private static boolean isTerminalStatus(String status) {
        return "accepted".equals(status) || "rejected".equals(status)
                || "expired".equals(status) || "failed".equals(status);
    }

    private static void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(literal("xtp")
                        .then(argument("x", DoubleArgumentType.doubleArg())
                                .then(argument("y", DoubleArgumentType.doubleArg())
                                        .then(argument("z", DoubleArgumentType.doubleArg())
                                                .executes(FastArrivalClient::xtpCommand))))));
    }

    private static int xtpCommand(CommandContext<FabricClientCommandSource> ctx) {
        double x = DoubleArgumentType.getDouble(ctx, "x");
        double y = DoubleArgumentType.getDouble(ctx, "y");
        double z = DoubleArgumentType.getDouble(ctx, "z");
        executeXtpc(x, y, z);
        return 1;
    }

    /** 模拟 /tp：单人本地传送，多人提交快速到达，不向服务器发送原版 tp。 */
    public static void executeXtpc(double x, double y, double z) {
        FindConfig config = OledaFind.config();
        Minecraft mc = Minecraft.getInstance();
        // /xtp 是显式快速到达命令,不受 拦截原版/tp 开关约束;但需要 bot 服务或本地飞行之一
        if (config == null || mc.player == null || mc.level == null) return;
        if (!cn.oleda.find.onboarding.ClientAccess.ready()) return;
        if (mc.hasSingleplayerServer()) {
            var server = mc.getSingleplayerServer();
            if (server != null) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                        "tp " + x + " " + y + " " + z);
            }
            showClientMessage(mc, "§e[欧乐达] 已接管本地传送");
            return;
        }
        if (!config.fastArrivalEnabled && !config.fastArrivalLocalRun) {
            showClientMessage(mc,
                    "§c[欧乐达] 快速到达(bot 服务) 与 允许本地运行(beta) 均未开启,请在设置中开启其一");
            return;
        }
        // 用户口径(2026-09-21):xtp 显式给了 y → 按「指定 y 降落」处理(反向 OBFS 扫描最近可达落点)
        submit(mc.player.getName().getString(), new FastArrivalTpParser.Target(x, z),
                mc.level.dimension().identifier().toString(), null, y, true);
    }

    static boolean allowCommand(String command) {
        return !interceptCommand(command);
    }

    /** Returns true when FinderLite consumed the command before vanilla sends it. */
    public static boolean interceptCommand(String command) {
        if (!cn.oleda.find.onboarding.ClientAccess.ready()) return false;
        // 小镇传送观察(2026-09-24):/home、/phome 名字、/ts 照发原命令,只布防「抓落点」。
        // 放在最前、且不看任何开关 —— 记账与快速到达的拦截是两件事。
        cn.oleda.find.town.TownCommandWatcher.observe(command);
        FindConfig config = OledaFind.config();
        Minecraft mc = Minecraft.getInstance();
        // 门槛 = fastArrivalInterceptTp(用户明确要求拦截)本身;bot 服务/本地飞行两个开关
        // 只决定拦截后的执行方式,不构成连坐门槛(21:1x 实测:两开关全关时劫持失效=语义错误)
        if (config == null || mc.player == null || mc.level == null) return false;
        var local = FastArrivalTpParser.parseLocal(command, mc.player.getX(), mc.player.getY(), mc.player.getZ(),
                mc.player.getName().getString());
        if (local.isEmpty()) return false;
        if (mc.hasSingleplayerServer()) {
            var target = local.get();
            var server = mc.getSingleplayerServer();
            if (server != null) {
                // 走集成服务器命令执行，单人生存不开作弊也能真正传送。
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                        "tp " + target.x() + " " + target.y() + " " + target.z());
            }
            showClientMessage(mc, "§e[欧乐达] 已接管本地传送");
            return true;
        }
        // 多人服:拦截开关关 = 不劫持原版 /tp(避免影响有作弊服务器/无关服务器;要模拟 /tp 用 /xtp)
        if (!config.fastArrivalInterceptTp || !cn.oleda.find.onboarding.ClientAccess.ready()) return false;
        if (!config.fastArrivalEnabled && !config.fastArrivalLocalRun) {
            // 两个执行方都关:提示后把 /tp 原样放行(消费掉命令 = 玩家按了回车什么也没发生,2026-09-19 用户报告)
            showClientMessage(mc,
                    "§c[欧乐达] 快速到达与本地飞行均未开启,本次 /tp 按原版执行");
            return false;
        }
        boolean accepted = submit(mc.player.getName().getString(),
                new FastArrivalTpParser.Target(local.get().x(), local.get().z()),
                mc.level.dimension().identifier().toString(), null, local.get().y(), true);
        // 未能受理(密钥未就绪/加密失败等,submit 内已有提示):放行原版命令,绝不让回车"没反应"
        return accepted;
    }

    /** Xaero World Map calls this before it performs its map-connection gate. */
    public static boolean interceptXaeroTeleport(int x, int z, String dimension) {
        return interceptMapTeleport("xaero", x, z, dimension);
    }

    /** VoxelMap 传送入口(VoxelConstants.playerRunTeleportCommand 的 mixin 回调):
     *  接管则它自拼的 tp 命令不再发出,交回时按 VoxelMap 原逻辑走。 */
    public static boolean interceptVoxelMapTeleport(double x, double z) {
        return interceptMapTeleport("voxelmap", x, z, null);
    }

    /**
     * 地图传送统一切口(Xaero / VoxelMap 共用;2026-09-19)。
     * 地图传送走 mod 自有入口(非原版 /tp),不受 fastArrivalInterceptTp 约束;
     * 每张地图有独立开关(默认都开),返回 true=已接管(调用方 cancel 原动作)。
     */
    public static boolean interceptMapTeleport(String map, double x, double z, String dimension) {
        return interceptMapTeleport(map, x, z, dimension, null);
    }

    /** Saved waypoints retain their own dimension and optional landing height. */
    public static boolean interceptMapTeleport(String map, double x, double z, String dimension, Double y) {
        FindConfig config = OledaFind.config();
        Minecraft mc = Minecraft.getInstance();
        if (config == null || mc.player == null || mc.level == null) return false;
        boolean enabled = "voxelmap".equals(map) ? config.voxelmapTeleportIntercept : config.xaeroTeleportIntercept;
        if (!enabled) return false;
        if (!cn.oleda.find.onboarding.ClientAccess.ready()) return true;
        // 仍需 bot 服务或本地飞行之一才能执行
        if (!config.fastArrivalEnabled && !config.fastArrivalLocalRun) {
            showClientMessage(mc,
                    "§c[欧乐达] 快速到达(bot 服务) 与 允许本地运行(beta) 均未开启,请在设置中开启其一");
            return false;
        }
        if (!cn.oleda.find.onboarding.ClientAccess.ready()) return true;
        if (mc.hasSingleplayerServer()) {
            var server = mc.getSingleplayerServer();
            if (server != null) {
                String playerName = mc.player.getName().getString();
                double playerY = y == null ? mc.player.getY() : y;
                String targetDim = dimension == null || dimension.isBlank() ? mc.level.dimension().identifier().toString() : dimension;
                server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                        "execute in " + targetDim
                                + " run tp " + playerName + " " + x + " " + playerY + " " + z));
            }
            return true;
        }
        boolean accepted = submit(mc.player.getName().getString(), new FastArrivalTpParser.Target(x, z),
                dimension == null || dimension.isBlank() ? mc.level.dimension().identifier().toString() : dimension, null, y);
        return accepted; // 未受理:交回地图自己的传送流程
    }

    public static boolean submit(String player, FastArrivalTpParser.Target target, String dimension) {
        return submit(player, target, dimension, null, null);
    }

    public static boolean submit(String player, FastArrivalTpParser.Target target, String dimension, String source) {
        return submit(player, target, dimension, source, null);
    }

    /** 结构点模式下单:/xfind 快速到达 解析出目标坐标后调用。 */
    public static boolean requestStructureArrival(int x, int z) {
        return requestStructureArrival(x, z, null);
    }

    /** 结构点的登记高度作为指定落点高度传入 bot 或本地寻路。 */
    public static boolean requestStructureArrival(int x, int y, int z) {
        return requestStructureArrival(x, z, (double) y);
    }

    /** `/xfind` 发起的结构到达保留指令结果反馈。 */
    public static boolean requestCommandStructureArrival(int x, int y, int z) {
        return requestStructureArrival(x, z, (double) y, true);
    }

    private static boolean requestStructureArrival(int x, int z, Double y) {
        return requestStructureArrival(x, z, y, false);
    }

    private static boolean requestStructureArrival(int x, int z, Double y, boolean commandInitiated) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return false;
        FindConfig config = OledaFind.config();
        if (config == null || (!config.fastArrivalEnabled && !config.fastArrivalLocalRun)) {
            showClientMessage(mc, "§c[欧乐达] 快速到达未开启（设置中开启 快速到达 或 允许本地运行）");
            return false;
        }
        return submit(mc.player.getName().getString(), new FastArrivalTpParser.Target(x, z),
                "minecraft:overworld", "structure_point", y, commandInitiated);
    }

    /** 点位选择界面下单(2026-09-21):带点位 y(指定 y 降落)+ source "waypoint"。 */
    public static boolean requestWaypointArrival(String name, double x, double y, double z, String dimension) {
        return requestWaypointArrival(name, x, y, z, dimension, false);
    }

    public static boolean requestWaypointArrival(String name, double x, double y, double z, String dimension,
                                                 boolean commandInitiated) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return false;
        FindConfig config = OledaFind.config();
        if (config == null || (!config.fastArrivalEnabled && !config.fastArrivalLocalRun)) {
            showClientMessage(mc, "§c[欧乐达] 快速到达未开启（设置中开启 快速到达 或 允许本地运行）");
            return false;
        }
        String dim = dimension == null || dimension.isBlank()
                ? mc.level.dimension().identifier().toString() : dimension;
        return submit(mc.player.getName().getString(), new FastArrivalTpParser.Target(x, z),
                dim, "waypoint", y, commandInitiated);
    }

    /** source:"structure_point"=结构点模式(/xfind 快速到达);"waypoint"=点位选择界面;null=地图传送。
     *  y 非空 = 指定 y 降落(bot 端反向 OBFS 扫描 / 本地飞行反向扫描后步行)。
     *  返回 true=已受理(下单或本地飞行启动);false=未受理(调用方别消费命令/别报"已提交")。 */
    public static boolean submit(String player, FastArrivalTpParser.Target target, String dimension, String source, Double y) {
        return submit(player, target, dimension, source, y, false);
    }

    private static boolean submit(String player, FastArrivalTpParser.Target target, String dimension,
                                  String source, Double y, boolean commandInitiated) {
        FindConfig config = OledaFind.config();
        if (config == null) return false;
        if (!cn.oleda.find.onboarding.ClientAccess.ready()) return false;
        config.normalizeFastArrival();
        Minecraft mc = Minecraft.getInstance();
        boolean gearReady = false;
        cn.oleda.find.localflight.GearCheck.Result gear = null;
        if (config.fastArrivalAutoSelect || config.fastArrivalLocalRun) {
            double distance = mc.player == null ? 1.0
                    : Math.hypot(target.x() - mc.player.getX(), target.z() - mc.player.getZ());
            gear = new cn.oleda.find.localflight.GearCheck()
                    .check(mc.player, Math.max(1.0, distance), config.localFlightMode);
            // 2026-12-23:自动=三叉戟优先/否则烟花,三叉戟=只认激流,烟花=只认烟花;装备判定已按档位给出 ok。
            gearReady = gear.ok;
        }
        boolean useLocal = cn.oleda.find.localflight.FlightModeSelector.choose(
                config.fastArrivalAutoSelect, config.fastArrivalLocalRun, gearReady)
                == cn.oleda.find.localflight.FlightModeSelector.Mode.LOCAL;
        if (!useLocal && config.fastArrivalAutoSelect && mc.player != null && gear != null) {
            String reason = gear.tridentSlot < 0
                    ? (gear.problems.isEmpty()
                            ? "没有可用的激流三叉戟"
                            : String.join("; ", gear.problems))
                    : gear.elytraSlot < 0 ? "没有可用的鞘翅或鞘翅耐久不足 5%"
                    : "本地飞行装备不足";
            if (ChatFeedback.shouldShow(commandInitiated, ChatFeedback.Level.PROGRESS)) {
                showClientMessage(mc, "§e[oleda] " + reason + "，本次改由 bot 飞行");
            }
        }
        currentCommandFeedback = commandInitiated;
        // Local flight owns pre-transit, including bot relays into the target dimension.
        if (config.fastArrivalAutoSelect) {
            System.out.println("[Oleda][route] 自动选择: "
                    + (useLocal ? "本地飞行(需要时先中转)" : "bot 飞行(本地装备不可用)")
                    + " 目标维度=" + dimension);
        }
        if (useLocal) {
            return submitLocal(target, dimension, source, y, commandInitiated);
        }
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        plain.addProperty("x", target.x());
        plain.addProperty("z", target.z());
        plain.addProperty("dimension", dimension);
        if (source != null && !source.isBlank()) plain.addProperty("source", source);
        // 指定 y 降落(点位/xtp):bot 端据此走反向 OBFS 扫描选最近可达落点
        if (y != null && Double.isFinite(y)) plain.addProperty("y", y);
        JsonObject body;
        try {
            if (!FastArrivalKeyManager.isReady()) {
                // 只走带退避的 ensureEnrolled:LP/下单路径每 tick 都会进这里,
                // 用 Now 变体清零退避计时会把 enroll 打成每 100ms 一发(0830 实测 8858 条拒绝刷屏)
                FastArrivalKeyManager.ensureEnrolled(Minecraft.getInstance());
                showError("正在绑定动态密钥,几秒后重试");
                return false; // 未受理:调用方放行原版命令,别让回车"没反应"
            }
            body = FastArrivalCrypto.seal(plain, FastArrivalKeyManager.currentKey(), "POST /v1/fast-arrivals");
            body.addProperty("kid", FastArrivalKeyManager.currentKid());
        } catch (Exception e) {
            showError("快速到达加密失败");
            return false;
        }
        // 递增代际:在途的旧 create 应答/通道响应全部作废,防止旧单状态污染新单。
        submitGeneration.incrementAndGet();
        LP_IN_FLIGHT.set(null); // A new order must not wait for an obsolete 20s discovery poll.
        autoAcceptArmedUntil = 0L;
        lastAutoAcceptedTpaHash = "";
        int createGen = CREATE.begin(lastSeenRequestId, plain);
        lastSeenUpdatedAt = 0L;
        lastPollAt = 0L;
        // 开启被动接收通道:无论 create 应答是否回来,状态都会经 self 通道推到 mod。
        channelActive = true;
        channelGraceUntil = System.currentTimeMillis() + CHANNEL_GRACE_MS;
        lastSeenRequestId = "";
        currentRequestId.set(null);
        autoAcceptedRequestId = "";
        currentStatus = "received";
        currentPhase = "received";
        currentActivity = "";
        currentBotId = "";
        currentBotUsername = "";
        currentProgress = 0.0f;
        currentTotalDistance = 0.0;
        currentRemainingDistance = 0.0;
        currentSpeed = 0.0;
        currentQueuePosition = 0;
        currentEtaSeconds = -1.0;
        currentTargetX = target.x();
        currentTargetZ = target.z();
        // 首发等待原请求完成；只有网络异常才预约重试，避免慢响应造成重复派单。
        pendingCreateRetryBody = body;
        sendCreate(body, createGen, !useLocal);
        return true;
    }

    /** 本地飞行(beta)下单:不触 API,直接启动 LocalFlightManager。目标 y 由 y 参数或表面决定。 */
    private static boolean submitLocal(FastArrivalTpParser.Target target, String dimension, String source,
                                       Double y, boolean commandInitiated) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return false;
        int iy = (y != null && Double.isFinite(y)) ? (int) Math.round(y) : cn.oleda.find.localflight.LocalFlightManager.NO_Y;
        boolean waypoint = "waypoint".equals(source);
        boolean ok = cn.oleda.find.localflight.LocalFlightManager.start(mc,
                (int) Math.round(target.x()), iy, (int) Math.round(target.z()), waypoint, dimension,
                commandInitiated);
        // start 返回 false 时 LocalFlightManager 内部已提示具体原因(如"已有飞行任务进行中"),
        // 这里不再叠一条误导性的"未能启动"
        if (ok && ChatFeedback.shouldShow(commandInitiated, ChatFeedback.Level.PROGRESS)) {
            showClientMessage(mc, "§e[欧乐达] 本地飞行启动:目标 " + target.x() + ", " + target.z()
                    + (iy != cn.oleda.find.localflight.LocalFlightManager.NO_Y ? " (y=" + iy + ")" : ""));
        }
        return ok;
    }

    /** 发出 create 请求。网络异常最多重试一次；POST 或 self 确认后不再重发。
     *  gen = 本次尝试代际:回调里代际不符即静默丢弃(首发迟到的超时/慢应答不得波及重试)。 */
    private static void sendCreate(JsonObject body, int gen, boolean releaseLocalForBot) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(OledaFind.config().fastArrivalApiUrl + "/v1/fast-arrivals"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
        } catch (IllegalArgumentException e) {
            // 地址非法:清掉重试体,否则 tick 每 5s 重发同一条非法 URL 反复弹错。
            CREATE.confirmed();
            pendingCreateRetryBody = null;
            failRequest("快速到达 API 地址无效");
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (cn.oleda.find.localflight.FlightHandoffPolicy.shouldReleaseLocalForBot(
                releaseLocalForBot, cn.oleda.find.localflight.LocalFlightManager.isRunning())) {
            cn.oleda.find.localflight.LocalFlightManager.releaseForBotHandoff(mc);
        }
        CompletableFuture<HttpResponse<String>> future = HTTP.sendAsync(request, cn.oleda.find.ApiHttp.jsonBodyHandler());
        future.thenAccept(response -> Minecraft.getInstance().execute(() -> {
            if (!CREATE.isCurrent(gen)) return; // 旧尝试的迟到应答:整包丢弃
            CREATE.confirmed();
            pendingCreateRetryBody = null; // 服务端已应答(无论成败),不再重试
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                try {
                    var envelope = com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject();
                    var json = FastArrivalCrypto.open(envelope, FastArrivalKeyManager.currentKey(), "resp");
                    if (json.has("requestId")) {
                        String rid = json.get("requestId").getAsString();
                        CREATE.confirmed(rid);
                        lastSeenRequestId = rid;
                        currentRequestId.set(rid);
                        lastSeenUpdatedAt = 0L; // 新单:首轮查询立即返回当前状态
                    }
                    updateFromJson(json);
                } catch (RuntimeException e) {
                    failRequest("快速到达响应解密失败");
                }
            } else {
                if (response.statusCode() == 401) FastArrivalKeyManager.invalidate();
                if (response.statusCode() == 425) {
                    // 服务端两段式会话还没放行就下了单。进服并注册完一般一两秒内放行(服务端
                    // 2026-12-13 起只认机器人私聊验证);等了很久还没放行才说明在等私聊验证。
                    failRequest(cn.oleda.find.secure.SecureSession.authorizationRejected());
                } else if (response.statusCode() == 409) {
                    // 失败视图是加密信封(没有明文 error 字段):解出来给真实原因,别只剩 HTTP 409
                    failRequest("快速到达失败: " + sealedOrPlainError(response));
                } else {
                    failRequest("快速到达失败: " + serverError(response));
                }
            }
        })).exceptionally(error -> {
            Minecraft.getInstance().execute(() -> {
                if (!CREATE.isCurrent(gen)) return; // self 已确认/已换单：迟到超时不能抹掉服务进度。
                if (pendingCreateRetryBody != null && CREATE.scheduleRetry(gen, System.currentTimeMillis())) {
                    currentPhase = "retrying";
                    currentActivity = "网络波动,5s后自动重试提交";
                    System.out.println("[FastArrivalClient] create 网络异常,5s后自动重试: " + error);
                    return;
                }
                CREATE.confirmed();
                pendingCreateRetryBody = null;
                failRequest("快速到达 API 连接失败");
            });
            return null;
        });
    }

    public static String currentRequestId() {
        return currentRequestId.get();
    }

    public static String currentStatus() { return currentStatus; }
    public static float currentProgress() { return currentProgress; }
    public static double currentTotalDistance() { return currentTotalDistance; }
    public static double currentRemainingDistance() { return currentRemainingDistance; }
    public static double currentSpeed() { return currentSpeed; }
    public static double currentEtaSeconds() { return currentEtaSeconds; }
    public static String currentPhase() { return currentPhase; }
    /** 排队位次(仅 queued 状态 >0):FIFO 队列中的第几位。 */
    public static int currentQueuePosition() { return currentQueuePosition; }
    public static String currentActivity() { return currentActivity; }
    public static String currentBotId() { return currentBotId; }
    public static String currentBotUsername() { return currentBotUsername; }
    public static double currentTargetX() { return currentTargetX; }
    public static double currentTargetZ() { return currentTargetZ; }
    public static boolean awaitingConfirmation() { return "awaiting_accept".equals(currentStatus); }
    public static String currentSource() { return currentSource; }

    private static final java.util.concurrent.atomic.AtomicReference<Object> LP_IN_FLIGHT =
            new java.util.concurrent.atomic.AtomicReference<>();

    /** A bot hint is only permission to refresh the player's authenticated self channel. */
    public static void onServerTaskHint() {
        long now = System.currentTimeMillis();
        if (now - lastServerTaskHintAt < 2_000L) return;
        lastServerTaskHintAt = now;
        pendingServerTaskHint = true;
    }

    private static void applyServerTaskHint(long now) {
        if (!pendingServerTaskHint || !cn.oleda.find.secure.SecureSession.hasSession()) return;
        pendingServerTaskHint = false;
        if (isTerminalStatus(currentStatus)) {
            CREATE.clear();
            currentRequestId.set(null);
            currentStatus = "";
            currentPhase = "";
            currentActivity = "";
        }
        nextDiscoveryAt = 0L;
        lastPollAt = 0L;
        lastSeenUpdatedAt = 0L;
        channelActive = true;
        channelGraceUntil = now + CHANNEL_GRACE_MS;
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        boolean inWorld = mc.player != null && mc.level != null;
        FindConfig config = OledaFind.config();
        // 退世界/断线/换服:清空全部请求状态。重登录后的遗留订单由下方"发现"通道重新认领。
        if (!inWorld) {
            if (wasInWorld) resetAllState();
            wasInWorld = false;
            return;
        }
        wasInWorld = true;
        if (config == null) return;
        // 动态密钥:进世界即自动绑定(已有则读配置解密,无则走 enroll 流程)。
        // bot 服务与本地飞行(beta)任一开启都需要身份(会话取参/取密钥的凭证),故放在服务开关判断之前。
        FastArrivalKeyManager.ensureEnrolled(mc);
        if (!config.fastArrivalEnabled) return;
        if (!cn.oleda.find.secure.SecureSession.hasSession()) return;
        long nowMs = System.currentTimeMillis();
        applyServerTaskHint(nowMs);
        // 只重试已发生网络异常的 create；self 确认会取消预约。
        JsonObject retryBody = pendingCreateRetryBody;
        int retryGen = CREATE.retry(nowMs);
        if (retryBody != null && retryGen >= 0) {
            currentPhase = "received";
            currentActivity = "";
            sendCreate(retryBody, retryGen, false); // 新尝试代际:首发迟到的超时不得再波及
            return;
        }
        // 被动接收通道:mod 只当下单器+进度显示器,状态一律由服务端按玩家身份推送(self 查询)。
        // 空闲期低频发现:认领 重登录遗留 / create 应答丢失的孤儿单。
        if (!channelActive && currentRequestId.get() == null && !isTerminalStatus(currentStatus)
                && nowMs >= nextDiscoveryAt) {
            channelActive = true;
            channelGraceUntil = nowMs + CHANNEL_GRACE_MS;
        }
        if (!channelActive) return;
        // 终态已推送并显示:关闭通道,清空单据状态,回到低频发现模式。
        if (isTerminalStatus(currentStatus)) {
            CREATE.clear();
            currentRequestId.set(null);
            currentStatus = "";
            currentPhase = "";
            currentActivity = "";
            channelActive = false;
            nextDiscoveryAt = nowMs + DISCOVERY_PERIOD_MS;
            return;
        }
        if (nowMs - lastPollAt < 100L) return;
        // 单飞 self 长轮询:服务端挂住连接,状态一变立即推回(≤400ms),无变化最多 20s 返回。
        Object pollOwner = new Object();
        if (!LP_IN_FLIGHT.compareAndSet(null, pollOwner)) return;
        lastPollAt = nowMs;
        final int gen = submitGeneration.get(); // 通道响应的代际校验基线
        final int connection = cn.oleda.find.secure.SecureSession.resourceConnection();
        final String requestKid = FastArrivalKeyManager.currentKid();
        final String requestKey = FastArrivalKeyManager.currentKey();
        String player = mc.player.getName().getString();
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        plain.addProperty("waitMs", 20000);
        // 增量长轮询:带上已见过的 updatedAt。服务端发现记录比这更新就立即返回。
        plain.addProperty("since", lastSeenUpdatedAt);
        JsonObject body;
        try {
            if (!FastArrivalKeyManager.isReady()) {
                LP_IN_FLIGHT.compareAndSet(pollOwner, null);
                FastArrivalKeyManager.ensureEnrolled(mc);
                return;
            }
            body = FastArrivalCrypto.seal(plain, requestKey, "POST /v1/fast-arrivals/query");
            body.addProperty("kid", requestKid);
        } catch (Exception e) {
            LP_IN_FLIGHT.compareAndSet(pollOwner, null);
            return;
        }
        String url = config.fastArrivalApiUrl + "/v1/fast-arrivals/self/query";
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        } catch (IllegalArgumentException e) {
            LP_IN_FLIGHT.compareAndSet(pollOwner, null);
            return;
        }
        HTTP.sendAsync(request, cn.oleda.find.ApiHttp.jsonBodyHandler()).whenComplete((response, error) -> Minecraft.getInstance().execute(() -> {
            try {
                if (gen != submitGeneration.get()) return; // 新单已提交:旧通道响应作废
                if (connection != cn.oleda.find.secure.SecureSession.resourceConnection()
                        || !cn.oleda.find.secure.SecureSession.hasSession()
                        || !java.util.Objects.equals(requestKid, FastArrivalKeyManager.currentKid())
                        || !java.util.Objects.equals(requestKey, FastArrivalKeyManager.currentKey())) return;
                if (error != null) {
                    // 网络/超时异常:退避 5s 再试,避免对挂掉的服务端热循环
                    lastPollAt = System.currentTimeMillis() + 5000L;
                    return;
                }
                if (response.statusCode() == 401) {
                    // 密钥被拒(吊销/服务端重置):清掉自动重绑,self 通道下一轮恢复
                    FastArrivalKeyManager.invalidate();
                    LP_IN_FLIGHT.compareAndSet(pollOwner, null);
                    lastPollAt = System.currentTimeMillis() + 5000L;
                    return;
                }
                if (response.statusCode() == 404) {
                    if (currentRequestId.get() == null) {
                        // self 空扫:当前无单。宽限期过后关通道,转入低频发现
                        if (System.currentTimeMillis() >= channelGraceUntil) {
                            channelActive = false;
                            nextDiscoveryAt = System.currentTimeMillis() + DISCOVERY_PERIOD_MS;
                        }
                        lastPollAt = System.currentTimeMillis() + 5000L;
                    } else {
                        // 已认领订单被服务端收单删除:终态此前已推送过,静默清屏关通道
                        lastSeenRequestId = currentRequestId.get();
                        CREATE.clear();
                        currentRequestId.set(null);
                        currentStatus = "";
                        currentPhase = "";
                        currentActivity = "";
                        channelActive = false;
                        nextDiscoveryAt = System.currentTimeMillis() + DISCOVERY_PERIOD_MS;
                    }
                    return;
                }
                if (response.statusCode() >= 500 || response.statusCode() == 429) {
                    // 5xx/429 与网络错误同权:退避重试。此前单个 502/504 就 failRequest 弹红
                    // 并停止轮询——而 bot 还在飞(CF/frp 链路尖峰时必现误报)。
                    lastPollAt = System.currentTimeMillis() + 5000L;
                    return;
                }
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    if (currentRequestId.get() == null) {
                        // 空扫期的 401/400(多为本机 token 配置问题):静默退避,不弹红刷屏
                        channelActive = false;
                        nextDiscoveryAt = System.currentTimeMillis() + DISCOVERY_PERIOD_MS;
                        lastPollAt = System.currentTimeMillis() + 5000L;
                    } else {
                        failRequest("快速到达查询失败: " + serverError(response));
                    }
                    return;
                }
                try {
                    var envelope = com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject();
                    var json = FastArrivalCrypto.open(envelope, requestKey, "resp");
                    if (!CREATE.acceptsSelf(json)) {
                        lastPollAt = System.currentTimeMillis() + 500L;
                        return;
                    }
                    // 认领:响应的 requestId 与本地不同 → 新订单(create 应答丢失的孤儿/重登录遗留)
                    if (json.has("requestId") && !json.get("requestId").isJsonNull()) {
                        String rid = json.get("requestId").getAsString();
                        if (!rid.equals(lastSeenRequestId)) {
                            lastSeenRequestId = rid;
                            lastAutoAcceptedTpaHash = "";
                            autoAcceptArmedUntil = 0L;
                            currentRequestId.set(rid);
                            lastSeenUpdatedAt = 0L;
                            terminalNotifiedId = "";
                            autoAcceptedRequestId = "";
                            System.out.println("[FastArrivalClient] self 通道认领订单 " + rid);
                        }
                    }
                    if (json.has("requestId") && !json.get("requestId").isJsonNull()) {
                        CREATE.confirmed(json.get("requestId").getAsString());
                        pendingCreateRetryBody = null;
                    }
                    updateFromJson(json);
                    if (isTerminalStatus(currentStatus)) {
                        // 终态已显示:关通道(保留 lastSeenRequestId 防止低频发现重复弹终态消息)
                        CREATE.clear();
                        currentRequestId.set(null);
                        currentStatus = "";
                        currentPhase = "";
                        currentActivity = "";
                        channelActive = false;
                        nextDiscoveryAt = System.currentTimeMillis() + DISCOVERY_PERIOD_MS;
                    }
                } catch (RuntimeException e) {
                    // 响应解析/解密失败：退避重试。限流打印留痕。
                    long nowMs2 = System.currentTimeMillis();
                    if (nowMs2 - lastParseWarnAt > 60_000L) {
                        lastParseWarnAt = nowMs2;
                        System.out.println("[FastArrivalClient] 响应解析失败(每分钟至多一条): " + e);
                    }
                    lastPollAt = System.currentTimeMillis() + 2000L;
                }
            } finally {
                LP_IN_FLIGHT.compareAndSet(pollOwner, null);
            }
        }));
    }

    /** 断线/退世界时彻底清空请求状态(含在途代际作废)。重登录后由发现通道重新认领。 */
    private static void resetAllState() {
        submitGeneration.incrementAndGet(); // 在途 create/通道回调全部作废
        CREATE.clear();
        pendingCreateRetryBody = null;
        currentRequestId.set(null);
        autoAcceptedRequestId = "";
        terminalNotifiedId = "";
        manualConfirmationNotifiedId = "";
        lastAutoAcceptedTpaHash = "";
        autoAcceptArmedUntil = 0L;
        lastSeenRequestId = "";
        currentStatus = "";
        currentPhase = "";
        currentActivity = "";
        currentBotId = "";
        currentBotUsername = "";
        currentSource = "";
        currentCommandFeedback = false;
        currentProgress = 0.0f;
        currentTotalDistance = 0.0;
        currentRemainingDistance = 0.0;
        currentSpeed = 0.0;
        currentQueuePosition = 0;
        currentEtaSeconds = -1.0;
        channelActive = false;
        pendingServerTaskHint = false;
        lastServerTaskHintAt = 0L;
        LP_IN_FLIGHT.set(null);
    }

    /** failed/expired 终态只弹一次聊天提示:此前 HUD 静默消失,玩家以为单还在处理。 */
    private static void notifyTerminal(String message) {
        String requestId = currentRequestId.get();
        if (requestId == null || requestId.equals(terminalNotifiedId)) return;
        terminalNotifiedId = requestId;
        Minecraft.getInstance().execute(() -> {
            if (Minecraft.getInstance().player != null) {
                showClientMessage(Minecraft.getInstance(), message);
            }
        });
    }

    public static void decide(String decision) {
        String requestId = currentRequestId.get();
        FindConfig config = OledaFind.config();
        Minecraft mc = Minecraft.getInstance();
        if (requestId == null || config == null || mc.player == null) return;
        String player = mc.player.getName().getString();
        JsonObject plain = new JsonObject();
        plain.addProperty("player", player);
        plain.addProperty("decision", decision);
        JsonObject body;
        try {
            if (!FastArrivalKeyManager.isReady()) return;
            body = FastArrivalCrypto.seal(plain, FastArrivalKeyManager.currentKey(), "POST /v1/fast-arrivals/decision");
            body.addProperty("kid", FastArrivalKeyManager.currentKid());
        } catch (Exception e) {
            return;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(config.fastArrivalApiUrl + "/v1/fast-arrivals/" + requestId + "/decision"))
                    // 公网映射尖峰可达 3s+,5s 超时会把"同意"无声丢掉(服务端收不到→永不回站)
                    .timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
            HTTP.sendAsync(request, cn.oleda.find.ApiHttp.jsonBodyHandler()).whenComplete((r, err) -> {
                if (err != null) System.out.println("[FastArrivalClient] decide 上报失败(服务端将由游戏内到达检测兜底): " + err);
            });
        } catch (IllegalArgumentException ignored) { }
        if (decision.equals("accept")) {
            // 武装自动同意窗口:真正让玩家动起来的是随后到达聊天栏的 /tpahere 邀请,
            // 那时本地状态多半已是 accepted/已清空——没有这个窗口就不会补发 /tpaccept。
            autoAcceptArmedUntil = System.currentTimeMillis() + AUTO_ACCEPT_ARM_MS;
        } else {
            autoAcceptArmedUntil = 0L; // 拒绝:整段窗口作废（也正好覆盖取消的场合）
        }
        currentStatus = decision.equals("accept") ? "accepted" : "rejected";
    }

    private static void updateFromJson(JsonObject json) {
        if (json.has("updatedAt") && !json.get("updatedAt").isJsonNull()) {
            long incomingUpdatedAt = json.get("updatedAt").getAsLong();
            if (incomingUpdatedAt < lastSeenUpdatedAt) return;
            lastSeenUpdatedAt = incomingUpdatedAt;
        }
        currentSource = json.has("source") && !json.get("source").isJsonNull() ? json.get("source").getAsString() : "";
        if (json.has("status")) currentStatus = json.get("status").getAsString();
        if (json.has("progress") && !json.get("progress").isJsonNull()) {
            float value = json.get("progress").getAsFloat();
            currentProgress = Math.max(0.0f, Math.min(1.0f, value > 1.0f ? value / 100.0f : value));
        }
        if (json.has("totalDistance") && !json.get("totalDistance").isJsonNull()) currentTotalDistance = finiteOrZero(json.get("totalDistance").getAsDouble());
        if (json.has("remainingDistance") && !json.get("remainingDistance").isJsonNull()) currentRemainingDistance = finiteOrZero(json.get("remainingDistance").getAsDouble());
        if (json.has("speed") && !json.get("speed").isJsonNull()) currentSpeed = finiteOrZero(json.get("speed").getAsDouble());
        currentEtaSeconds = json.has("etaSeconds") && !json.get("etaSeconds").isJsonNull()
                ? finiteOrUnknown(json.get("etaSeconds").getAsDouble()) : -1.0;
        currentPhase = json.has("phase") && !json.get("phase").isJsonNull() ? json.get("phase").getAsString() : "";
        currentActivity = json.has("activity") && !json.get("activity").isJsonNull() ? json.get("activity").getAsString() : "";
        if (json.has("botId") && !json.get("botId").isJsonNull()) currentBotId = json.get("botId").getAsString();
        if (json.has("botUsername") && !json.get("botUsername").isJsonNull()) currentBotUsername = json.get("botUsername").getAsString();
        currentQueuePosition = json.has("queuePosition") && !json.get("queuePosition").isJsonNull()
                ? Math.max(0, json.get("queuePosition").getAsInt()) : 0;
        if (json.has("x") && !json.get("x").isJsonNull()) currentTargetX = finiteOrValue(json.get("x").getAsDouble());
        if (json.has("z") && !json.get("z").isJsonNull()) currentTargetZ = finiteOrValue(json.get("z").getAsDouble());
        if (isTerminalStatus(currentStatus)) {
            // 终态进度归位 + 一次性聊天提示:此前 JSON 终态只让 HUD 静默消失,
            // "请求已过期/失败"文案永远不可达,玩家不知道单没了。
            currentProgress = currentStatus.equals("accepted") ? 1.0f : 0.0f;
            String detail = json.has("error") && !json.get("error").isJsonNull()
                    ? json.get("error").getAsString() : "";
            if (currentStatus.equals("failed")) {
                // 失败原因(bot 端收敛的 elytra_failed/超时明细)在视图 error 字段里,如实带给玩家
                notifyTerminal("§c[欧乐达] 快速到达失败,bot 已中止本次任务"
                        + (detail.isBlank() ? "" : "(原因: " + detail + ")"));
            } else if (currentStatus.equals("expired")) {
                notifyTerminal("§7[欧乐达] 快速到达请求已过期,可重新发起");
            } else if (currentStatus.equals("accepted") && currentCommandFeedback) {
                notifyTerminal("§a[欧乐达] 快速到达完成");
            }
        }
        // 自动接受 bot 的传送确认：不需要玩家手动点按钮。
        if ("awaiting_accept".equals(currentStatus)) {
            FindConfig config = OledaFind.config();
            String rid = currentRequestId.get();
            if (config != null && !config.fastArrivalAutoAccept && rid != null
                    && !rid.equals(manualConfirmationNotifiedId)) {
                manualConfirmationNotifiedId = rid;
                showClientMessage(Minecraft.getInstance(), "§e[oleda] Bot 已到达；自动同意传送已关闭，请点击邀请的[接受]或输入 /tpaccept。");
            }
            Minecraft.getInstance().execute(FastArrivalClient::autoAccept);
        }
    }

    private static void autoAccept() {
        FindConfig config = OledaFind.config();
        if (config == null || !config.fastArrivalAutoAccept) return;
        String requestId = currentRequestId.get();
        if (requestId == null || requestId.isEmpty() || requestId.equals(autoAcceptedRequestId)) return;
        if (!"awaiting_accept".equals(currentStatus)) return;
        autoAcceptedRequestId = requestId;
        decide("accept");
    }

    private static double finiteOrZero(double value) { return Double.isFinite(value) ? Math.max(0.0, value) : 0.0; }
    private static double finiteOrUnknown(double value) { return Double.isFinite(value) ? Math.max(0.0, value) : -1.0; }
    private static double finiteOrValue(double value) { return Double.isFinite(value) ? value : 0.0; }

    private static void failRequest(String message) {
        currentRequestId.set(null);
        currentStatus = "failed";
        currentPhase = "";
        currentActivity = "";
        showError(message);
    }

    private static String serverError(HttpResponse<String> response) {
        try {
            var json = com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject();
            if (json.has("error") && !json.get("error").isJsonNull()) {
                return "HTTP " + response.statusCode() + ": " + json.get("error").getAsString();
            }
        } catch (RuntimeException ignored) { }
        return "HTTP " + response.statusCode();
    }

    /**
     * create 的失败应答可能是「加密信封里的失败视图」(409:无空闲 bot/派单异常等)——
     * 先试信封解出 error/status,解不开再退回明文解析(2026-09-21 核对整改)。
     */
    private static String sealedOrPlainError(HttpResponse<String> response) {
        try {
            var envelope = com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject();
            var view = FastArrivalCrypto.open(envelope, FastArrivalKeyManager.currentKey(), "resp");
            String detail = view.has("error") && !view.get("error").isJsonNull()
                    ? view.get("error").getAsString() : "";
            if (detail.isBlank() && view.has("status") && !view.get("status").isJsonNull()) {
                detail = view.get("status").getAsString();
            }
            if (!detail.isBlank()) {
                return "HTTP " + response.statusCode() + ": " + detail;
            }
        } catch (RuntimeException ignored) { }
        return serverError(response);
    }

    private static void showClientMessage(Minecraft mc, String message) {
        if (mc != null && mc.player != null) {
            mc.gui.hud.getChat().addClientSystemMessage(cn.oleda.find.HudText.component(Component.literal(message)));
        }
    }

    private static void showError(String message) {
        Minecraft.getInstance().execute(() -> {
            if (Minecraft.getInstance().player != null) {
                showClientMessage(Minecraft.getInstance(), "§c[欧乐达] " + message);
            }
        });
    }
}
