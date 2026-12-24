package cn.oleda.find.localflight;

import cn.oleda.find.FindConfig;
import cn.oleda.find.OledaFind;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * 飞行复盘遥测（2026-10-10 新版本任务）：一行一个 JSON 事件，追加写
 * {@code config/oleda/flight-telemetry.jsonl}（超过 2MB 轮转为同名 .1，只留一份旧档）。
 *
 * <p>目的：把「纯激流巡航 + 中断接替」的实机数据攒下来，离线复盘继续调参 ——
 * 每发释放的结算判定（耐久Δ）/ 速度包线 / 接替介入时长 / 重触发成败 / 趟末阶段耗时。
 * 开关 {@link FindConfig#flightTelemetry}（默认开，游戏内配置可关）。
 *
 * <p>红线：遥测绝不能影响飞行 —— 所有写入异常一律吞掉；本类不碰任何游戏状态。
 *
 * <p>事件一览（ev 字段）：
 * <ul>
 *   <li>{@code flight_start}：mode/src（下发|降级）/target/cruise_y；</li>
 *   <li>{@code kick_release}：第 n 次真踢释放 —— held_ms/sent/spin/hv（当下水平 m/s）/
 *       peak（本踢周期峰值 m/s）/dist/relay/attempt；</li>
 *   <li>{@code kick_settle}：上一发结算判定 —— delta（耐久Δ）/settled/consec（连续未结算发数）/
 *       attempt_before；</li>
 *   <li>{@code relay_on}：判中断进入接替期 —— reason/silent_ms/released/consec/pause_ms/attempt；</li>
 *   <li>{@code relay_off}：确认恢复 —— reason（spin|durability）/attempt_before；</li>
 *   <li>{@code pos_jump}：服务器校正/位置跳变（1.3.2，诊断硬停）—— dx/dy/dz/moved/vlen/phase；</li>
 *   <li>{@code reopen}：兜底重展鞘翅（1.3.2）—— fall_dist/phase/y/n；</li>
 *   <li>{@code relay_lift}：接替保底实际抬速（1.3.3，限流 250ms）—— hv_before/floor_mps/toward；</li>
 *   <li>{@code spd}：巡航速度脉冲采样（1.3.4，4Hz）—— hv/y/dist/kick/relay；
 *       {@code kick_release.imp} = 本发实得推力增益（自上一发以来的峰值 − 上一发释放时速度）；</li>
 *   <li>{@code flight_end}：outcome/ms/dist/peak_mps/phase 秒表/samples（巡航每 2s 速度采样）。</li>
 * </ul>
 * 通用字段：t=epoch ms、d=距起飞 ms、f=本趟 id、seq=行号。
 */
public final class FlightTelemetry {

	private static final long MAX_BYTES = 2L * 1024 * 1024;
	/** 1.3.16:收包记录在 netty 线程、飞行记录在主线程——写文件必须串行。 */
	private static final Object LOCK = new Object();
	private static final String FILE_NAME = "flight-telemetry.jsonl";

	/** 本趟 id 与起点时刻:飞行记录在主线程写、netty 线程也会读,必须保证可见。 */
	private static volatile String flightId = "";
	private static volatile long t0;
	private static long seq;
	private static volatile boolean probeActive;

	private FlightTelemetry() {
	}

	/** 新一趟飞行：重置本趟上下文并发 flight_start。 */
	public static void flightStart(boolean riptide, String srcTag, String target, int cruiseY, String note) {
		flightStart(riptide, srcTag, target, cruiseY, note, null);
	}

	static void flightStart(boolean riptide, String srcTag, String target, int cruiseY, String note, FlightParams params) {
		JsonObject o = new JsonObject();
		o.addProperty("mode", riptide ? "riptide" : "firework");
		o.addProperty("src", srcTag);
		o.addProperty("target", target);
		o.addProperty("cruise_y", cruiseY);
		if (note != null) o.addProperty("note", note);
		synchronized (LOCK) {
			t0 = System.currentTimeMillis();
			flightId = Long.toHexString(t0 & 0xFF_FFFF_FFFFL)
					+ "-" + Integer.toHexString((int) (Math.random() * 0x10000));
			seq = 0;
			pendingReleaseSrc = null;
			probeActive = riptide && params != null && enabled();
			if (probeActive) {
				o.addProperty("probe", "r22p1");
				o.addProperty("packets", packetLogEnabled());
				o.add("tuning", FlightProbe.settings(params));
			}
			sessionActive = true;
			write("flight_start", o);
		}
	}

	static boolean probeEnabled() {
		return sessionActive && probeActive && enabled();
	}

	static void probeTicks(JsonObject batch) {
		if (batch != null && probeEnabled()) write("probe_ticks", batch);
	}

	public static void kickRelease(int n, long heldMs, boolean sent, boolean spin,
			double hvMps, double peakMps, double dist, boolean relay, int attempt,
			double y, boolean fallFlying, double impulseMps, long ivlMs) {
		kickRelease(n, heldMs, sent, spin, hvMps, peakMps, dist, relay, attempt,
				y, fallFlying, impulseMps, ivlMs, null);
	}

	static void kickRelease(int n, long heldMs, boolean sent, boolean spin,
			double hvMps, double peakMps, double dist, boolean relay, int attempt,
			double y, boolean fallFlying, double impulseMps, long ivlMs, JsonObject release) {
		JsonObject o = new JsonObject();
		if (release != null) o.add("probe", release);
		o.addProperty("n", n);
		o.addProperty("held_ms", heldMs);
		o.addProperty("sent", sent);
		o.addProperty("spin", spin);
		o.addProperty("hv", round1(hvMps));
		o.addProperty("peak", round1(peakMps));
		o.addProperty("dist", round1(dist));
		o.addProperty("relay", relay);
		o.addProperty("attempt", attempt);
		o.addProperty("y", round1(y));
		o.addProperty("ff", fallFlying);
		// 本发实际推力增益(1.3.4):自上一发释放以来的速度峰值 − 上一发释放时速度。
		// 直接量化「这一脚有没有吃满」——速度调参的核心指标。
		o.addProperty("imp", round1(impulseMps));
		// 本发起踢时生效的踢间隔(1.3.7,A/B 实验分组键:ivl=800 是 A 档、700 是 B 档)。
		o.addProperty("ivl", ivlMs);
		write("kick_release", o);
	}

	/**
	 * 巡航速度脉冲采样(1.3.4,4Hz):第一次能把「弹射上升→间隙衰减」的锯齿曲线完整画出来。
	 * 与 kick_release.imp 配合,可把匀速段损耗拆成「脉冲幅度×占空比」两项。
	 */
	public static void spd(double hvMps, double y, double dist, boolean kicking, boolean relay,
			double x, double z) {
		JsonObject o = new JsonObject();
		o.addProperty("hv", round1(hvMps));
		o.addProperty("y", round1(y));
		o.addProperty("dist", round1(dist));
		o.addProperty("kick", kicking);
		o.addProperty("relay", relay);
		// 绝对坐标(1.3.7):把「服务器拒绝态」钉在地图上——区带形状/进出一致性靠它定位。
		o.addProperty("x", round1(x));
		o.addProperty("z", round1(z));
		write("spd", o);
	}

	/** 节拍遥测（r9d 诊断）：和 spd 同拍写入，4Hz；window = 上一窗里相邻两拍间隔的统计。 */
	public static void pace(int fps, String window) {
		JsonObject o = new JsonObject();
		o.addProperty("fps", fps);
		if (window != null) o.addProperty("win", window);
		write("pace", o);
	}

	public static void kickSettle(int delta, boolean settled, int consec, int attemptBefore) {
		JsonObject o = new JsonObject();
		o.addProperty("delta", delta);
		o.addProperty("settled", settled);
		o.addProperty("consec", consec);
		o.addProperty("attempt_before", attemptBefore);
		write("kick_settle", o);
	}

	public static void relayOn(String reason, long silentMs, int released, int consec, long pauseMs, int attempt,
			double x, double z, double dist) {
		JsonObject o = new JsonObject();
		o.addProperty("reason", reason);
		o.addProperty("silent_ms", silentMs);
		o.addProperty("released", released);
		o.addProperty("consec", consec);
		o.addProperty("pause_ms", pauseMs);
		o.addProperty("attempt", attempt);
		o.addProperty("x", round1(x));
		o.addProperty("z", round1(z));
		o.addProperty("dist", round1(dist));
		write("relay_on", o);
	}

	/** @param episodeMs 本段接替总时长(ms;从首次判中断到本次恢复);@param covered 接替期净推进格数。 */
	public static void relayOff(String reason, int attemptBefore, long episodeMs, double covered) {
		JsonObject o = new JsonObject();
		o.addProperty("reason", reason);
		o.addProperty("attempt_before", attemptBefore);
		o.addProperty("episode_ms", episodeMs);
		o.addProperty("covered", round1(covered));
		write("relay_off", o);
	}

	/** 服务器校正/位置跳变(1.3.2,诊断硬停成因):tick 间位移与速度严重不符时记录。 */
	public static void posJump(double dx, double dy, double dz, double moved, double vlen, String phase,
			double x, double z, String pace) {
		JsonObject o = new JsonObject();
		o.addProperty("dx", round1(dx));
		o.addProperty("dy", round1(dy));
		o.addProperty("dz", round1(dz));
		o.addProperty("moved", round1(moved));
		o.addProperty("vlen", round1(vlen));
		o.addProperty("phase", phase);
		// 跳变发生时的绝对坐标(1.3.7):拽人区带的边界靠逐个跳变点定位。
		o.addProperty("x", round1(x));
		o.addProperty("z", round1(z));
		o.addProperty("pace", pace); // r9d
		write("pos_jump", o);
	}

	/** 兜底重展鞘翅(1.3.2):硬停若伴随收翼事件,一次对照即可定性。 */
	public static void reopen(double fallDist, String phase, double y, int count) {
		JsonObject o = new JsonObject();
		o.addProperty("fall_dist", round1(fallDist));
		o.addProperty("phase", phase);
		o.addProperty("y", round1(y));
		o.addProperty("n", count);
		write("reopen", o);
	}

	/** 接替抬速(1.3.3):接替保底实际施加时记录(限流 250ms)——验证「恢复即抬」是否生效。 */
	private static long lastLiftAt;
	public static void relayLift(double hvBeforeMps, double floorTick, boolean towardTarget, long nowMs) {
		if (nowMs - lastLiftAt < 250) {
			return;
		}
		lastLiftAt = nowMs;
		JsonObject o = new JsonObject();
		o.addProperty("hv_before", round1(hvBeforeMps));
		o.addProperty("floor_mps", round1(floorTick * 20));
		o.addProperty("toward", towardTarget);
		write("relay_lift", o);
	}

	/**
	 * 覆盖率实测(1.3.20):辅助补速 tick 占进入水平决策的巡航 tick 比例；coast 提前返回不计。
	 * 为什么需要它:assist_lift 有 100ms 限流,连续补速会被合并记成一笔,只能给覆盖率**下限**
	 * (主人问「4% 是不是全程只有 4% 覆盖」时无法作答)。这里精确计数辅助补速，不代表全阶段全部速度写入率。
	 * assist=辅助提速写入的拍数;relay=接替期保底写入的拍数(主人授权的唯一保底,性质不同)。
	 */
	public static void assistCoverage(long assistTicks, long relayTicks, long cruiseTicks,
			double maxPercent, long deniedTicks) {
		JsonObject o = new JsonObject();
		o.addProperty("assist_ticks", assistTicks);
		o.addProperty("relay_ticks", relayTicks);
		o.addProperty("cruise_ticks", cruiseTicks);
		double pct = cruiseTicks > 0 ? 100.0 * assistTicks / cruiseTicks : 0.0;
		o.addProperty("cover_pct", round1(pct));
		o.addProperty("total_cover_pct", cruiseTicks > 0
				? round1(100.0 * (assistTicks + relayTicks) / cruiseTicks) : 0);
		o.addProperty("max_cover_pct", maxPercent);
		o.addProperty("denied_ticks", deniedTicks);
		write("assist_cover", o);
	}

	/**
	 * 辅助速度提升记录(1.3.18 授权;1.3.19 改跟随服务器报价):跌破(目标−gap)闩锁、把水平速度
	 * 补回「服务器报价−余量」时记一笔。quote_mps=服务器最近一次自己报的速度,target_mps=本次
	 * 实际用的动态目标——复盘「有没有跟住服务器、有没有越过报价」全靠这两个字段。
	 */
	public static void assistLift(double hvBeforeMps, double liftMps, double dist, boolean towardTarget,
			long nowMs, double quoteMps, double targetMps) {
		if (nowMs - lastAssistLiftAt < 100) {
			return;
		}
		lastAssistLiftAt = nowMs;
		JsonObject o = new JsonObject();
		o.addProperty("hv_before", round1(hvBeforeMps));
		o.addProperty("lift_mps", round1(liftMps));
		o.addProperty("dist", round1(dist));
		o.addProperty("toward", towardTarget);
		o.addProperty("quote_mps", round1(quoteMps));
		o.addProperty("target_mps", round1(targetMps));
		write("assist_lift", o);
	}

	private static long lastAssistLiftAt;

	/** 踢饥饿看门狗(1.3.13 接替期;1.3.15 扩到全巡航,限流 5s):>5s 无真实释放时记录现场——
	 *  kicking/using 残留(卡死,可自愈) vs 三叉戟不在手/耐久≤5%(合法停踢)靠这些字段区分。 */
	private static long lastKickStarveAt;
	public static void kickStarve(boolean using, boolean spin, boolean kicking, boolean hasTrident,
			double durPct, double dist, long starveMs, long nowMs) {
		if (nowMs - lastKickStarveAt < 5000) {
			return;
		}
		lastKickStarveAt = nowMs;
		JsonObject o = new JsonObject();
		o.addProperty("using", using);
		o.addProperty("spin", spin);
		o.addProperty("kicking", kicking);
		o.addProperty("has_trident", hasTrident);
		o.addProperty("dur_pct", round1(durPct));
		o.addProperty("dist", round1(dist));
		o.addProperty("starve_ms", starveMs);
		write("kick_starve", o);
	}

	// ── 1.3.16 全流程记录(主人指令):收发动作包 / 按键变化 / 操作事件 ─────────────

	/** 会话进行中(mod 自动飞行或手飞会话)。包/按键记录都以它为闸——非会话期零开销。 */
	private static volatile boolean sessionActive;

	public static boolean sessionActive() {
		return sessionActive;
	}

	private static long autoKeyUseAt;
	private static boolean autoKeyUseDown;

	/** 程序化操作 use 键(踢循环/清理路径)后立即调用:按键轮询据此把该次变化标 src=auto。 */
	public static void autoKeyUse(boolean down) {
		autoKeyUseAt = System.currentTimeMillis();
		autoKeyUseDown = down;
	}

	/** 该次 use 键变化是否发生在程序化操作后 150ms 内(轮询判 src 用)。 */
	public static boolean recentAutoKeyUse(boolean down, long nowMs) {
		return down == autoKeyUseDown && nowMs >= autoKeyUseAt && nowMs - autoKeyUseAt < 150;
	}

	public static boolean packetLogEnabled() {
		try {
			FindConfig cfg = OledaFind.config();
			return cfg != null && cfg.flightTelemetry && cfg.flightPacketLog;
		} catch (Throwable t) {
			return false;
		}
	}

	public static boolean moveVerbose() {
		try {
			FindConfig cfg = OledaFind.config();
			return cfg != null && cfg.flightMoveVerbose;
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * 释放来源标记(1.3.18 诊断):在调用 gameMode.releaseUsingItem / stopUsingItem 之前打点,
	 * 下一个 release_use 包记录会带上 `src=xxx`,一个航班即可坐实「多出的 RELEASE 是谁发的」。
	 * netty 线程也可能发包,故用 volatile;打点后若 2s 内没有对应包则自然被下一次覆盖。
	 */
	public static void markRelease(String src) {
		pendingReleaseSrc = src;
	}

	/** 发出包记录(1.3.16,Connection mixin):type=use_item/release_use/swing/fall_flying/input/move。 */
	public static void pktOut(String type, String extra) {
		if (!sessionActive || !packetLogEnabled()) {
			return;
		}
		if ("release_use".equals(type)) {
			String src = pendingReleaseSrc;
			pendingReleaseSrc = null;
			if (src != null) {
				extra = extra == null ? "src=" + src : extra + ",src=" + src;
			}
		}
		write("pkt", packetFields("out", type, extra));
	}

	public static void pktIn(String type, String extra) {
		if (!sessionActive || !packetLogEnabled()) return;
		write("pkt", packetFields("in", type, extra));
	}

	/** 最近一次释放的调用来源(见 markRelease)。 */
	private static volatile String pendingReleaseSrc;

	/** HEAD 可能在转交主线程前后各经过一次。只在主线程采集玩家状态。 */
	public static void motionIn(String extra, Object packet, Vec3 motion, boolean mainThread, LocalPlayer player) {
		if (!sessionActive || !packetLogEnabled()) return;
		JsonObject o = packetFields("in", "motion", extra);
		if (probeActive) {
			o.addProperty("thread", mainThread ? "main" : "network");
			o.addProperty("packet_id", System.identityHashCode(packet));
			FlightProbe.velocity(o, "packet_", motion);
			if (mainThread) {
				o.addProperty("tick", player.tickCount);
				FlightProbe.velocity(o, "before_", player.getDeltaMovement());
			}
		}
		write("pkt", o);
	}

	public static boolean probePackets() {
		return sessionActive && probeActive && packetLogEnabled();
	}

	public static void positionIn(String extra, int id, LocalPlayer player, Vec3 positionBefore, Vec3 velocityBefore) {
		if (!sessionActive || !packetLogEnabled()) return;
		JsonObject o = packetFields("in", "teleport", extra);
		if (probeActive && player != null && positionBefore != null && velocityBefore != null) {
			o.addProperty("teleport_id", id);
			o.addProperty("tick", player.tickCount);
			Vec3 delta = player.position().subtract(positionBefore);
			o.addProperty("dx", FlightProbe.round(delta.x));
			o.addProperty("dy", FlightProbe.round(delta.y));
			o.addProperty("dz", FlightProbe.round(delta.z));
			FlightProbe.velocity(o, "before_", velocityBefore);
			FlightProbe.velocity(o, "after_", player.getDeltaMovement());
		}
		write("pkt", o);
	}

	/** 客户端收到的世界时间和玩家列表延迟，只用于离线比较时间同步间隔。 */
	public static void serverClock(long gameTime, LocalPlayer player) {
		if (!probePackets() || player == null) return;
		JsonObject o = new JsonObject();
		o.addProperty("game_time", gameTime);
		o.addProperty("tick", player.tickCount);
		var info = player.connection.getPlayerInfo(player.getUUID());
		if (info != null) o.addProperty("ping_ms", info.getLatency());
		write("probe_clock", o);
	}

	private static JsonObject packetFields(String dir, String type, String extra) {
		JsonObject o = new JsonObject();
		o.addProperty("dir", dir);
		o.addProperty("pkt", type);
		if (extra != null) {
			o.addProperty("extra", extra);
		}
		return o;
	}

	/** 按键变化记录(1.3.16):name=forward/back/left/right/jump/sneak/sprint/use/attack;
	 *  src=auto(程序化)或 user(本人)——手飞与自动飞共用同一条时间轴。 */
	public static void key(String name, boolean down, String src) {
		if (!sessionActive) {
			return;
		}
		JsonObject o = new JsonObject();
		o.addProperty("key", name);
		o.addProperty("down", down);
		o.addProperty("src", src);
		write("key", o);
	}

	/** 操作事件(1.3.16):如 abort(用户中断)/emergency(应急)。 */
	public static void op(String name, String detail) {
		JsonObject o = new JsonObject();
		o.addProperty("name", name);
		if (detail != null) {
			o.addProperty("detail", detail);
		}
		write("op", o);
	}

	public static void flightEnd(String outcome, long ms, double dist, double peakMps, long[] phaseMs, List<String> samples) {
		sessionActive = false;
		probeActive = false;
		JsonObject o = new JsonObject();
		o.addProperty("outcome", outcome);
		o.addProperty("ms", ms);
		o.addProperty("dist", round1(dist));
		o.addProperty("peak_mps", round1(peakMps));
		JsonObject ph = new JsonObject();
		for (var e : FlightController.Phase.values()) {
			int i = e.ordinal();
			if (i < phaseMs.length) ph.addProperty(e.name().toLowerCase(), Math.round(phaseMs[i] / 100.0) / 10.0);
		}
		o.add("phase_s", ph);
		if (samples != null && !samples.isEmpty()) {
			JsonArray arr = new JsonArray();
			for (String s : samples) arr.add(s);
			o.add("samples", arr);
		}
		write("flight_end", o);
		// 本趟最后一行已经写完,常开的句柄在这里放手(飞行途中一直开着,见 appendLine)
		synchronized (LOCK) {
			closeWriter();
		}
	}

	public static long sinceStart() {
		return t0 > 0 ? Math.max(0, System.currentTimeMillis() - t0) : 0;
	}

	// ── 内部 ────────────────────────────────────────────────────────────────

	private static boolean enabled() {
		try {
			FindConfig cfg = OledaFind.config();
			return cfg != null && cfg.flightTelemetry;
		} catch (Throwable t) {
			return false;
		}
	}

	private static double round1(double v) {
		return Math.round(v * 10.0) / 10.0;
	}

	private static void write(String type, JsonObject fields) {
		if (!enabled()) {
			return;
		}
		try {
			long now = System.currentTimeMillis();
			Path path = FabricLoader.getInstance().getConfigDir()
					.resolve("oleda").resolve(FILE_NAME);
			synchronized (LOCK) {
				if (!sessionActive && !"flight_end".equals(type)) return;
				JsonObject root = new JsonObject();
				root.addProperty("t", now);
				root.addProperty("d", Math.max(0, now - t0));
				root.addProperty("f", flightId);
				root.addProperty("seq", ++seq);
				root.addProperty("ev", type);
				for (var e : fields.entrySet()) {
					root.add(e.getKey(), e.getValue());
				}
				appendLine(path, root + System.lineSeparator());
			}
		} catch (Throwable ignored) {
			// 红线:遥测任何异常都不得影响飞行
			synchronized (LOCK) {
				closeWriter();   // 写失败的句柄不再沿用;之后的行重新开,或者按单次写处理
			}
		}
	}

	/** 本趟飞行期间一直开着的写入句柄,只在 {@link #LOCK} 里碰。 */
	private static java.io.BufferedWriter writer;

	/**
	 * 追加一行。飞行中句柄一直开着(原来每个事件都要开关一次文件,收包记录还是在网络线程上写),
	 * 每行照样立刻落盘,文件内容与逐次打开时相同;不在飞行中时写一次开一次。超过上限就轮转成 .1。
	 * 调用方必须持有 {@link #LOCK}。
	 */
	static void appendLine(Path path, String line) throws java.io.IOException {
		try {
			if (Files.size(path) > MAX_BYTES) {
				// Windows 上句柄开着挪不动文件,先关;挪失败不拦写入(这一行会重新开句柄接着写)。
				closeWriter();
				Files.move(path, path.resolveSibling(FILE_NAME + ".1"),
						StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (Exception ignored) {
			// 轮转失败不拦写入（最多文件继续变大）
		}
		if (writer == null) {
			Files.createDirectories(path.getParent());
			if (!sessionActive) {
				Files.writeString(path, line, StandardCharsets.UTF_8,
						StandardOpenOption.CREATE, StandardOpenOption.APPEND);
				return;
			}
			writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
		writer.write(line);
		writer.flush();
	}

	/** 关掉常开句柄(一趟结束、轮转、或写失败之后)。调用方必须持有 {@link #LOCK}。 */
	static void closeWriter() {
		java.io.BufferedWriter open = writer;
		writer = null;
		if (open == null) return;
		try {
			open.close();
		} catch (Exception ignored) {
			// 红线:遥测任何异常都不得影响飞行
		}
	}
}
