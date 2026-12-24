package cn.oleda.find.town;

import cn.oleda.find.FastArrivalKeyManager;
import cn.oleda.find.OledaFind;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * 小镇传送命令观察与落点抓取（2026-09-24）。
 *
 * <p>用户口径：玩家在服务器里敲
 * <ul>
 *   <li>{@code /home}（<b>首词精确匹配</b>，{@code /sethome} 之类绝不算）—— 检测是否瞬移，
 *       瞬移了就把落点存档并上报云端；没瞬移（比如没设过家）什么都不记；</li>
 *   <li>{@code /phome 名字}、{@code /ts} —— 同理；但玩家是<b>椰汁橙 / 潮汐亭</b>
 *       的时候以 bot 的点位表为准，这两种命令不做本地检测（bot 数据更权威）；</li>
 *   <li>落点必须是「传送后那一瞬间的精确坐标」—— 主路径走位置包
 *       （{@code handleMovePlayer} 应用后立刻取），兜底才是每 tick 的跳变检测。</li>
 * </ul>
 *
 * <p>本类不拦截命令（原命令照发），只「布防 → 观察 → 记账 → 上报」。命令字符串来自
 * {@code FastArrivalClient.interceptCommand}（无前导斜杠）。
 */
public final class TownCommandWatcher {

    /** 一次布防的有效期（对齐 bot 端 waitTeleport 的 12s）。 */
    private static final long ARM_TTL_MS = 12_000L;
    /** 一次瞬移至少要有这么大位移（防走位/击退误判；原版步行远小于它，
     *  激流巡航峰值 12.5 格/拍也低于它）。 */
    private static final double JUMP_MIN_BLOCKS = 16.0;

    private static String armedKind = "";
    private static String armedName = "";
    private static String armedCommand = "";
    private static long armedAt;
    private static String lastObservedCommand = "";
    private static long lastObservedAt;
    /** 本拍布防是否已经抓到落点（抓到后就本次布防不再重复记）。 */
    private static boolean captured;

    /** 上一 tick 的玩家位置（跳变兜底用）。 */
    private static double lastX, lastY, lastZ;
    private static String lastDim = "";
    private static boolean haveLast;

    /** 上传节流与退避。 */
    private static long nextFlushAt;
    private static long nextEnclosureFlushAt;

    private TownCommandWatcher() {}

    /** 玩家是否刚完成一次小镇传送（供 LocalFlightManager 的 PRE_TRANSIT 等待）。 */
    public static boolean teleported() {
        return captured;
    }

    /**
     * 手动解除布防（飞行流程收尾）。**同时清 captured**。
     *
     * <p>不清的话有会话残留：上一趟的 captured=true 留在这里，下一趟 PRE_TRANSIT 命令刚发出去
     * 就第一拍放行（0.0s「已传送至」而落点根本没抓）。抓到自己落点那条路不走这里
     * —— 它必须让 captured 活着当「已落地」信号，见 {@link #clearArm()}。
     */
    public static void disarm() {
        clearArm();
        captured = false;
    }

    /** 只清布防字段，**不动 captured**（抓点成功后要用它当落地信号）。 */
    private static void clearArm() {
        armedKind = "";
        armedName = "";
        armedCommand = "";
    }

    /** 中继传送的伪 kind：不是小镇传送命令，只用来给落点抓取布防。 */
    private static final String RELAY_KIND = "relay";

    /**
     * 中继传送布防（用户口径 2026-09-26「明明已经接受 bot tpahere 了，为什么还显示等 tpahere」）。
     *
     * <p>中继那一脚是**别组的 bot** 用 {@code /tpahere} 把玩家拉过去的，走的不是
     * {@code /home·/phome·/ts}，所以 {@link #observe} 永远布不上防 → 玩家真的被传过去了
     * 也抓不到落点 → PRE_TRANSIT 只能干等满 45s 超时（还打一行「传送未生效」）。
     * 客户端自动发出 {@code /tpaccept} 的那一刻调这里补上布防。
     *
     * <p>落点是别组的点，记进本镇 phome 会污染候选表 —— 所以 {@link #capture} 对
     * RELAY_KIND 只置 captured、不记账不上报。
     */
    public static void armRelay() {
        armedKind = RELAY_KIND;
        armedName = "";
        armedCommand = "";
        armedAt = System.currentTimeMillis();
        captured = false;
    }

    /**
     * 中继等待期间的续期:没布防、也还没抓到落地时才补一次布防。
     *
     * <p>两个必要场景:
     * ① 布防有 12s 的 TTL(对齐 bot 端 waitTeleport),而中继要等 bot 长途赶过来、
     *    上限是 45s —— 只在同意那一刻布一次防,超过 12s 就自己失效了,照样抓不到落地;
     * ② 云端没给出 bot 用户名时不武装自动同意,「同意」是玩家自己敲的,那就没有任何钩子
     *    能告诉我们去布防。
     *
     * <p>⚠ 已抓到(captured)时**什么都不做** —— 否则会把刚抓到的落地信号清掉,
     * PRE_TRANSIT 又看不到落地了。
     */
    public static void armRelayIfIdle() {
        if (!armedKind.isEmpty() || captured) return;
        armRelay();
    }

    /**
     * 观察一条即将发出的命令（由 interceptCommand 调用；总是放行原命令）。
     * 幂等：同一命令 1s 内的重复观察（双钩子/mixin 各一次）不会重复布防。
     */
    public static void observe(String command) {
        if (command == null) return;
        String cmd = command.trim();
        if (cmd.startsWith("/")) cmd = cmd.substring(1).trim();
        if (cmd.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (!armedKind.isEmpty() && cmd.equals(lastObservedCommand) && now - lastObservedAt < 1000L) {
            // 两种情形都会走到这：① 同一条命令被两个钩子各看了一遍（正常）；
            // ② 玩家 1s 内自己又敲了一遍同一句（例如刚手动 /home 完立刻下单）。
            // 两种都必须把「这次布防已抓到落点」清掉 —— 否则新发出的那条命令会拿**上一次**
            // 的 captured 直接放行（0.0s 就「已传送至」，落点却没记）。同时把窗口顺延重新起算。
            captured = false;
            armedAt = now;
            return;
        }
        String[] kindAndName = classify(command);
        if (kindAndName == null) return;
        String kind = kindAndName[0];
        String name = kindAndName[1];
        lastObservedCommand = cmd;
        lastObservedAt = now;
        armedKind = kind;
        armedName = name;
        armedCommand = cmd;
        armedAt = now;
        captured = false;
    }

    /**
     * 纯解析（可单测）：命令 → {@code {kind, name}}；不是小镇传送命令返回 null。
     * <b>首词精确匹配</b>：{@code /sethome}、{@code /homes}、{@code /tspawn} 一律不算；
     * {@code /ts} 必须无参数（带参数的 ts 不认，避免误伤别的插件）。
     */
    public static String[] classify(String command) {
        if (command == null) return null;
        String cmd = command.trim();
        if (cmd.startsWith("/")) cmd = cmd.substring(1).trim();
        if (cmd.isEmpty()) return null;
        String[] parts = cmd.split("\\s+");
        String head = parts[0].toLowerCase(java.util.Locale.ROOT);
        if (head.equals("home")) {
            return new String[]{"home", cmd};
        }
        if (head.equals("phome") && parts.length >= 2) {
            // 名字可能带空格（如 "(禁止删除)潮汐亭基地"），原样取首词之后的全部内容
            return new String[]{"phome", cmd.substring(parts[0].length()).trim()};
        }
        if (head.equals("ts") && parts.length == 1) {
            return new String[]{"ts", ""};
        }
        return null;
    }

    /**
     * 位置包应用后（mixin on handleMovePlayer 的 RETURN）：只要布防中且位移够大，
     * 这一瞬的玩家坐标就是服务端刚设的传送落点 —— 精确、无延迟。
     */
    public static void onPositionApplied() {
        if (armedKind.isEmpty() || captured) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) return;
        LocalPlayer p = mc.player;
        // 乘客态位置包不落到本体（1.21.11 handleMovePlayer：`if (!player.isPassenger()) setValues…`），
        // 这时读到的 p 坐标是「还没随载具同步的旧值」，拿它当传送落点会记错。
        if (p.isPassenger()) return;
        String dim = dimOf(mc.level);
        double moved = haveLast
                ? Math.hypot(p.getX() - lastX, Math.hypot(p.getY() - lastY, p.getZ() - lastZ))
                : JUMP_MIN_BLOCKS;
        if (moved < JUMP_MIN_BLOCKS && dim.equals(lastDim)) {
            lastX = p.getX();
            lastY = p.getY();
            lastZ = p.getZ();
            lastDim = dim;
            haveLast = true;
            return;
        }
        capture(mc, p, dim);
    }

    /** 每客户端 tick：布防超时、跳变兜底、上报队列补传。 */
    public static void tick(Minecraft mc) {
        if (!armedKind.isEmpty()) {
            if (System.currentTimeMillis() - armedAt > ARM_TTL_MS) {
                disarm();
            }
        }
        LocalPlayer p = mc == null ? null : mc.player;
        Level level = mc == null ? null : mc.level;
        if (p != null && level != null) {
            String dim = dimOf(level);
            if (haveLast) {
                double moved = Math.hypot(p.getX() - lastX, Math.hypot(p.getY() - lastY, p.getZ() - lastZ));
                // 兜底：某些插件式传送不发位置包（骑乘/载具等），靠每 tick 的跳变检测补上
                if (!armedKind.isEmpty() && !captured && (moved >= JUMP_MIN_BLOCKS || !dim.equals(lastDim))) {
                    capture(mc, p, dim);
                }
            }
            lastX = p.getX();
            lastY = p.getY();
            lastZ = p.getZ();
            lastDim = dim;
            haveLast = true;
        } else {
            haveLast = false;
        }
        flushUploads(mc);
        flushEnclosureUploads(mc);
    }

    /** 记账：本地存档 + 入上报队列（云端校验/汇总）。 */
    private static void capture(Minecraft mc, LocalPlayer p, String dim) {
        captured = true;
        String kind = armedKind;
        String name = armedName;
        String command = armedCommand;
        double x = p.getX();
        double y = p.getY();
        double z = p.getZ();
        long now = System.currentTimeMillis();
        // 中继(/tpahere 拉人)：落点是**别组**的点位，记进本镇 phome 会污染候选表 ——
        // 这里只当「落地信号」用，抓到即解防，不记账、不上报。
        if (RELAY_KIND.equals(kind)) {
            System.out.println("[Oleda][town] 中继落地 → (" + fmt(x) + "," + fmt(y) + "," + fmt(z) + ") " + dim + "(不记账)");
            clearArm();
            return;
        }
        TownPoints.Entry entry = new TownPoints.Entry(x, y, z, dim, now);
        String town = TownPoints.town();
        // 椰汁橙 / 潮汐亭：phome / ts 以 bot 点位表为准，不做本地检测/上报（用户口径）；
        // /home 是自己的家，任何小镇都照记。**记账与否都要置 captured** —— 飞行前的
        // PRE_TRANSIT 段靠它判断「这一脚传送落地了没有」。
        boolean recordable = "home".equals(kind) || !TownPoints.isSpecialTown();
        if ("home".equals(kind) || "phome".equals(kind)) {
            TransitEnclosureScanner.arm(kind, command, name);
        }
        if (!recordable) {
            System.out.println("[Oleda][town] " + kind + " 落地(" + town + " 由 bot 点位表为准,不记账)");
            clearArm();
            return;
        }
        if ("home".equals(kind)) {
            TownPoints.putHome(name, entry);
            TownPoints.enqueueUpload("home", town, name, x, y, z, dim, now);
            System.out.println("[Oleda][town] 记录 home '" + name + "' → (" + fmt(x) + "," + fmt(y) + "," + fmt(z) + ") " + dim);
        } else {
            TownPoints.putTownPoint(town, kind, name, entry);
            TownPoints.enqueueUpload(kind, town, name, x, y, z, dim, now);
            System.out.println("[Oleda][town] 记录 " + kind + (name.isEmpty() ? "" : " '" + name + "'")
                    + " 小镇=" + (town.isEmpty() ? "?" : town) + " → (" + fmt(x) + "," + fmt(y) + "," + fmt(z) + ") " + dim);
        }
        // 静默记账，不弹提示（用户口径：不要提示）；抓到后立刻解除布防，避免同一次传送被二次记账。
        // ⚠ 用 clearArm 不是 disarm —— disarm 会把 captured 一起清掉，PRE_TRANSIT 就再也看不到落地了。
        clearArm();
    }

    /** 上报队列补传：每次一条、2s 节流；失败退避（attempts 指数放宽，20 次后丢弃）。 */
    private static void flushUploads(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) return; // 只在世界里传
        long now = System.currentTimeMillis();
        if (now < nextFlushAt) return;
        TownPoints.Pending head = TownPoints.peekUpload();
        if (head == null) return;
        String town = head.town.isEmpty() ? TownPoints.town() : head.town;
        if (!"home".equals(head.kind) && town.isEmpty()) {
            // 小镇还不知道，先转到队尾（等手动配置 / 识别出小镇后再传），不挡后面的
            TownPoints.rotateUpload();
            nextFlushAt = now + 5_000L;
            return;
        }
        if (head.attempts >= 20) {
            TownPoints.completeUpload(head); // 放弃（服务器一直拒/网络一直断）
            return;
        }
        if (!FastArrivalKeyManager.isReady()) {
            nextFlushAt = now + 5_000L;
            return;
        }
        nextFlushAt = now + (head.attempts == 0 ? 2_000L : Math.min(60_000L, 2_000L << Math.min(5, head.attempts)));
        cn.oleda.find.town.TownApi.report(head.kind, town, head.name,
                head.x, head.y, head.z, head.dimension,
                ok -> {
                    if (ok) {
                        TownPoints.completeUpload(head);
                    } else {
                        TownPoints.failUpload(head);
                    }
                });
    }

    /** Third-party phome enclosure reports: bounded exponential backoff, never API spam. */
    private static void flushEnclosureUploads(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) return;
        long now = System.currentTimeMillis();
        if (now < nextEnclosureFlushAt) return;
        TownPoints.ClosedTownPoint head = TownPoints.peekEnclosureReport();
        if (head == null) return;
        if (head.attempts() >= 20) {
            TownPoints.completeEnclosureReport(head);
            return;
        }
        if (!FastArrivalKeyManager.isReady()) {
            nextEnclosureFlushAt = now + 5_000L;
            return;
        }
        nextEnclosureFlushAt = now + (head.attempts() == 0
                ? 5_000L : Math.min(300_000L, 5_000L << Math.min(6, head.attempts())));
        cn.oleda.find.town.TownApi.reportEnclosure(head, ok -> {
            if (ok) TownPoints.completeEnclosureReport(head);
            else TownPoints.failEnclosureReport(head);
        });
    }

    /** 维度短名（去掉 minecraft: 前缀；本地档案与云端都用这个口径）。 */
    public static String dimOf(Level level) {
        ResourceKey<Level> key = level.dimension();
        String s = key.identifier().toString();
        return s.startsWith("minecraft:") ? s.substring("minecraft:".length()) : s;
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }
}
