package cn.oleda.find.localflight;

import cn.oleda.find.OledaFind;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * 单段飞行控制器(bot elytra-pilot.js 全流程同款):起飞 → 上升 → 巡航 → 精细逼近 → 降落。
 *
 * 与 bot 对齐的关键机制(全部有 bot 行号依据,见各方法注释):
 * - 起飞三步:跳 → 确认离地 → 显式发 START_FALL_FLYING 包(startFallFlying() 只设客户端
 *   标志不发包,必须补发 ServerboundPlayerCommandPacket,否则服务器视角仍在地面)→ 150ms 后点火;
 * - 激流巡航使用服务器动量、近场减速包线、按条件触发的动态补速；
 *   中断重试期使用接替保底，确认恢复后撤销；没有旧水平直驱或 coast 常驻保底。
 * - 垂直托底:低于高度带时每 tick 注入 vel.y(激流 0.35 / 烟花 0.1,bot L1771-1777);
 * - 激流蓄力-释放循环(〇.9.13):服务端在收到 RELEASE_USE_ITEM 且蓄力 ≥10 tick 才结算弹射
 *   (反编译 MultiPlayerGameMode.releaseUsingItem 实证:先发 ServerboundPlayerActionPacket
 *   (RELEASE_USE_ITEM) 再清实体状态)。〇.9.11 前的版本直接调 p.releaseUsingItem()(实体
 *   方法,零网络包),服务端永远收不到「释放」→ 从未弹过。用户手动飞行=按下/松开天然走
 *   gameMode.releaseUsingItem,这是 mod 与手动的唯一差异;
 * - 中断检测与重触发(2026-09-19 起,2026-10-10 两轮增强):速度塌陷检测(远场硬跌 → 进接替,
 *   CollapseWatch,主信号) + spin 沉默慢通道兜底；耐久变化只作为存活证据和遥测，
 *   重触发状态机见 KickReArm；不再提供耐久快速中断实验。
 * - 降落:分段绝对钳速缓降(垂直 6.0/2.0/0.25 @ 50/5 界,水平上限 0.25,bot L2157-2253);
 * - 落点安全:危险方块表 + 上方净空,岩浆顶转应急平台(bot L3491-3549);
 * - safeStop:一切失败路径受控缓降,绝不高空收翼(bot safeElytraStop L1207-1233);
 * - 耐久 5% 红线全阶段(含降落段)触发应急;不丢装备,绝不箱子补三叉戟。
 *
 * 服务器记账原则:换手/换槽一律走 handleContainerInput(SWAP) 或 setSelectedSlot
 * (hotbar 自动同步 carried item),绝不直接改客户端背包内容。
 */
public final class FlightController {

	/** 调试日志开关。2026-09-19 修复:此前 `!Boolean.getBoolean(...)` 取反写错 = 默认全开,
	 *  每个玩家的日志都在实时打调参遥测(泄密 + 噪音)。现在默认关;
	 *  排查时用启动参数 `-Dfinderlite.flightDebug=true` 打开。飞行/运镜的诊断日志共用本开关。 */
	public static final boolean DEBUG = Boolean.getBoolean("finderlite.flightDebug");

	// 飞行参数集中在 FlightParams；默认使用内置参数。
	// 连接服务器并通过会话校验后使用服务器配置，退出会话恢复默认参数。
	// 安全红线与看门狗保留在控制器中，不随服务器配置变更。

	/** 巡航三叉戟视觉蓄力时长(纯本地视觉,零网络包):按住 3000ms 后松开,循环展示。 */
	public static final long TRIDENT_VISUAL_HOLD_MS = 3000;
	/** 巡航三叉戟视觉两次展示的间隔(纯本地视觉,零网络包)。 */
	public static final long TRIDENT_VISUAL_GAP_MS = 1500;
	public static final double BOUNCE_DROP_BLOCKS = 5;
	public static final int BOUNCE_MAX = 2;
	public static final int RELAUNCH_MAX = 2;
	public static final long TAKEOFF_STALL_MS = 5000;
	/** 起飞血量红线:掉了 ≥2 颗中止,低于 14 不再尝试(bot L1654-1661, L116)。 */
	public static final float TAKEOFF_HEALTH_DROP = 2.0f;
	public static final float TAKEOFF_MIN_HEALTH = 14.0f;
	public static final long CRUISE_TIMEOUT_MS = 30 * 60_000L;
	public static final long ASCEND_TIMEOUT_MS = 60_000L;
	/** 停滞看门狗:30s 窗口水平均速(riptide 15 / 烟花 18,dist>500 才判,2 窗确认)。
	 * <p>实测补充(2026-09-13):纯激流中位 211 m/s、峰值 317 m/s,远高于本门槛,
	 * 失效时趴窝 8~15 m/s ——那正是本看门狗该发作的情形。
	 * (取数时暂改为 1 才能采到纯激流数据,正式行为必须回到 15。) */
	public static final double STALL_MPS_RIPTIDE = 15;
	/** 烟花巡航实测水平均速约 30 m/s(2026-10-21 用户实测报错「均速 30 m/s」)。
	 * <p>旧的 40 高于正常烟花巡航速度本身,导致没带三叉戟、纯烟花飞行时必然被
	 * 「巡航停滞」中断;烟花是低速推进机制,阈值应低于典型巡航值。18 只会在真正
	 * 掉速(点火失败/鞘翅失效,通常跌到 10 m/s 以下)时触发,且仍要连续两个窗口。 */
	public static final double STALL_MPS_FIREWORK = 18;
	public static final double STALL_MIN_DIST = 500;
	/** 激流存活看门狗(2026-09-19):巡航踢照发,但服务端 spin 旗持续沉默这么久
	 *  (且沉默期里已有 ≥2 发**确认未结算**的释放 —— 最新一发的结算结果尚不可知、不计入,
	 *  即至少 3 发真实释放)→ 判「服务端已停止激流结算」(RIPTIDE-SPEED-zh.md §5 的成串失效:
	 *  连续 15+ 次不结算),进入自动重触发:暂停几轮踢再重踢一发(见 KickReArm)。
	 *  自适应放宽:踢间隔翻倍时按 2×间隔+400 取大(见构造器),避免较长的默认循环被误判。 */
	public static final long KICK_ALIVE_TIMEOUT_MS = 2000;
	/** 判失效前,沉默期里至少要有 2 发**已确认未结算**的释放(最新一发的结果尚不可知,不计;
	 *  即合计至少 3 发真实释放)。单次哑火不算,成串才算。 */
	public static final int KICK_DEAD_RELEASES = 2;
	/** r15（2026-12-15）：位置校正后客户端速度还高于这个值 = 保留速度的校正，不开恢复档。 */
	public static final double RECOVERY_START_MAX_MPS = 150.0;
	/** 应急降落扫描半径阶梯。 */
	public static final int[] PLATFORM_SCAN_RADII = {16, 64, 128};
	/** 进度看门狗(bot cruise_no_progress L2138-2145):2min 内目标距离缩短 <100 → 中止。 */
	public static final long PROGRESS_WINDOW_MS = 120_000L;
	public static final double PROGRESS_MIN_BLOCKS = 100;
	/** 遥测日志节流。 */
	private static final long TELEMETRY_MS = 1000;

	/** 每 tick 控制后的状态。 */
	public enum Phase { ASCEND, CRUISE, APPROACH, DESCEND, WALK_TO_TARGET, ARRIVED, EMERGENCY, FAILED }

	/** 「没有指定 y」哨兵（与 {@link LocalFlightManager#NO_Y} 同值）。 */
	public static final int NO_Y = LocalFlightManager.NO_Y;

	public Phase phase = Phase.ASCEND;
	public String message = "";

	private final Minecraft mc;
	private final GearCheck gear;
	private final BlockPos target;
	private final boolean riptideMode;
	private double takeoffCenterX, takeoffCenterZ;
	/**
	 * 巡航高度（先按「近程低巡航」初值，巡航中由地形前视守卫按需抬高）。
	 *
	 * <p>2026-09-24 用户口径「降落太慢」实测根因：下降速度由鞘翅气动决定（~2.6-3.4 格/拍,
	 * 已近自由落体终速 3.9,指令值几乎没用）,所以唯一能砍的是**下降距离** ——
	 * 短途也先爬 400 再降 300 格,光降落就 6.4s(占整趟一半)。现在按「起飞点/目标较高者 + 140」
	 * 起算（并保底目标上方 60 格）,再由前视守卫保证不撞地形。
	 */
	private int cruiseY;
	/** 本 tick 巡航实际使用的释放俯仰（度）；速度自适应俯冲时由 stopKick 使用。 */
	private double currentCruisePitchDeg;
	/** 指定降落 y（NO_Y=无指定：降落时解析目标柱顶面）。 */
	private final int specifiedY;
	/** 指定 y 时 OBFS 反向扫描选出的落点（feet 方块；null=未找到，回退目标柱顶面）。 */
	private BlockPos landingSpot;
	/** OBFS 扫描尝试次数/下次时刻（区块补载慢时最多重试 3 次，每次间隔 1s——bot 有同款重试）。 */
	private int landingScanAttempts;
	private long nextLandingScanAt;
	private final LandingDescent landingDescent = new LandingDescent();

    static double safeDescentSpeed(double requested, double gap, double dy,
            double slowSpeed, double midThreshold, boolean fallFlying) {
        return LandingDescent.safeSpeed(requested, gap, dy, slowSpeed, midThreshold, fallFlying);
    }

	private static final double CRUISE_CLIMB_PITCH_DEG = -20.0;
	private static final double CRUISE_DESCENT_PITCH_DEG = 12.0;

	/**
	 * Speed-adaptive cruise dive: only below target speed, above (or at) the target
	 * altitude, and still above the lower edge of the altitude band. Never dive
	 * while the aircraft is already below the target altitude.
	 */
	static boolean shouldCruiseDive(double speedMps, double dy, double band,
			double belowMps, double divePitchDeg) {
		return divePitchDeg > 0.0 && belowMps > 0.0
				&& speedMps < belowMps && dy <= 0.0 && dy > -band;
	}

	/**
	 * Resolve the pitch used for both gliding and releasing in cruise.
	 * Altitude-band corrections take priority even while a trident charge is held.
	 * Below the target within the band, prefer the more upward-facing of the glide
	 * pitch and the configured release pitch so altitude does not settle at the
	 * lower edge.
	 */
	static double cruiseControlPitchDeg(double dy, double band, double speedMps,
			boolean kicking, double cruisePitchRad, double kickReleasePitchDeg,
			double diveBelowMps, double divePitchDeg) {
		if (dy > band) return CRUISE_CLIMB_PITCH_DEG;
		if (dy < -band) return CRUISE_DESCENT_PITCH_DEG;
		if (shouldCruiseDive(speedMps, dy, band, diveBelowMps, divePitchDeg)) {
			return divePitchDeg;
		}
		double glidePitchDeg = Math.toDegrees(cruisePitchRad);
		double basePitchDeg = kicking && kickReleasePitchDeg != 0.0
				? kickReleasePitchDeg : glidePitchDeg;
		if (dy > 0.0) return Math.min(basePitchDeg, glidePitchDeg);
		return basePitchDeg;
	}

	/**
	 * At speed, use the configured climb and dive as limits. Near level flight the elytra
	 * needs about 0.02 blocks/tick of lift against gravity, with lift proportional to speed.
	 * Look half a second ahead so we level out before crossing the target again.
	 */
	static double trimCruisePitch(double dy, double vy, double band, double speedMps,
			double glidePitchRad, double diveBelowMps, double divePitchDeg, double fallback) {
		if (Math.abs(dy) >= band || speedMps < RECOVERY_START_MAX_MPS
				|| glidePitchRad >= 0 || diveBelowMps <= 0 || divePitchDeg <= 0) return fallback;
		double climbLimit = Math.toDegrees(glidePitchRad);
		double diveLimit = shouldCruiseDive(speedMps, dy, band, diveBelowMps, divePitchDeg)
				? divePitchDeg : 0;
		double levelPitch = -Math.toDegrees(0.02 / (0.128 * speedMps / 20.0));
		double predictedError = dy - 10.0 * vy;
		double pitch = levelPitch + predictedError / band * climbLimit;
		return Math.clamp(pitch, climbLimit, diveLimit);
	}

	/** DESCEND 段落地但滑不到落点的计时（>2s 转步行/报到达，防无限空转）。 */
	private long descendGroundSince;
	/** 步行段「Baritone 空手」重发寻路的次数/时刻（刚落地区块未载好时首算常空手）。 */
	/**
	 * 寻路目标半径：先 1（真的站到目标格/紧邻），反复到不了就放宽到 2 ——
	 * 2026-09-24 用户报「男中音试图穿过石墙」:目标格本身进不去时(机器内部/被墙围死),
	 * GoalNear(1) 会让它一直贴着墙磨。放宽后能"到附近就收",不再磨墙。
	 */
	private int walkGoalRadius = 1;
	/** 落地后步行段状态。 */
	private boolean walkStarted;
	private long walkStartAt;
	/** 落地步行出发时离目标的距离(格):Loading 盒背景进度条的起点,见 {@link #walkToTargetProgress()}。 */
	private double walkStartDist;
	private long lastGlideAt;
	private static final int WALK_REPATH_MAX = 2;
	private static final long WALK_STALL_TIMEOUT_MS = 10_000L;
	private static final double WALK_PROGRESS_EPSILON = 0.5;
	private WalkRetryGate walkRetryGate = new WalkRetryGate(WALK_REPATH_MAX);
	private final WalkProgressWatchdog walkProgressWatchdog =
			new WalkProgressWatchdog(WALK_STALL_TIMEOUT_MS, WALK_PROGRESS_EPSILON);
	/** 步行段看门狗：超过则按当前距目标判定（bot final_approach 30s 的同位放宽——本段可能跨地形）。 */
	private static final long WALK_TIMEOUT_MS = 90_000L;
	/** 本趟飞行的调参表快照(FlightParams.current()):中途会话下发/清除不影响进行中的飞行。 */
	private final FlightParams par;
	/** 激流存活看门狗/自动重触发状态机(纯逻辑,便于单测)。 */
	private final KickReArm reArm;
	/** 服务器位置校正后的短时恢复档；只缩短既有踢循环，不写速度。 */
	private final CruiseRecoveryBurst cruiseRecovery = new CruiseRecoveryBurst();
	/** 进入巡航后的前几踢快档：只压缩间隔/蓄力，不写任何速度。 */
	private final CruiseEntryBurst cruiseEntry = new CruiseEntryBurst();
	/** 巡航出脚门(r8):服务端速度估计不高于门槛才放行下一脚；只管放行，不写速度。 */
	private final CruiseKickGate cruiseGate = new CruiseKickGate();
	private final CruiseKickBurst cruiseBurst = new CruiseKickBurst();
	/** r9 连踢档:本脚是不是连踢档起的(起踢时定下,松手前的判据跟着它走;只管巡航踢)。 */
	private boolean burstKick;
	/** r9:刚到的速度包比客户端上一拍高出 BOOST_GAIN_MPS 以上(推力到账);读包线程置位,主循环读后清。 */
	private volatile boolean serverBoostSeen;
	private volatile long pendingServerCorrectionAt;
	private long consumedServerCorrectionAt;
	/** 速度塌陷检测(1.3.1,纯逻辑):纯激流远场速度硬跌=服务器不认动量,spin/耐久Δ 都抓不到。 */
	private final CollapseWatch collapse = new CollapseWatch();
	/** spin 沉默判失效阈值(由踢间隔自适应,见 KICK_ALIVE_TIMEOUT_MS)。 */
	private final long kickAliveTimeoutMs;

	private long ascendStart;
	private long cruiseStart;
	private final CruiseMetrics cruiseMetrics = new CruiseMetrics();
	private final FlightProbe probe = new FlightProbe();
	private long lastFireworkAt;
	private long lastKickAt;
	private long kickStartedAt = -1;
	private boolean kicking;
	private int lastReleaseTick = -1;
	/** Only our own synthetic held use may bypass vanilla's two-hand start loop. */
	private boolean kickUseKeyHeld;
	/** Keep vanilla from re-consuming offhand food while the release settles. */
	private boolean handoffUseBarrier;
	private static FlightController useOwner;
	private final LocalPlayer flightPlayer;
	/** Diagnostics only: never used as speed permission or as an assist target. */
	private static volatile long lastDiagnosticQuoteAt;
	private long lastCruiseDropDiagnosticAt;
	private double diagnosticCruisePeakMps;
	/** Actual item charge ticks and relaunch timing for vertical takeoff kicks. */
	private final TakeoffChargeGate takeoffChargeGate = new TakeoffChargeGate();
	/** Packet-order-safe handoff from a player use to the automatic trident charge. */
	private final TakeoffUseHandoff takeoffUseHandoff = new TakeoffUseHandoff();
	/** The first takeoff kick sends one explicit release even if the local using latch is clear. */
	private boolean takeoffServerUseCleared;
	/** 起飞辅助仅在已确认离地爬升后发生短暂回落时启用，离地进入巡航后由阶段门天然关闭。 */
	private boolean takeoffAssistActive;
	private int takeoffAssistCount;
	/** 本次起飞已开始的激流踢数；仅用于起飞阶段遥测。 */
	private int takeoffKickAttemptCount;
	/** 已向服务器真实释放的起飞踢数；只用于连续无上升时的起步辅助门。 */
	private int takeoffReleaseCount;
	/** Clientbound motion vertical speed observed since the latest takeoff release. */
	private volatile double takeoffMotionVy;
	private long takeoffReleaseAt;
	private int takeoffUnansweredRetries;
	/** 真踢开始时主手三叉戟损伤值(下一发起踢时算上一发的结算耐久Δ,结算遥测与恢复证据；-1=不可用)。 */
	private int kickStartDamage = -1;
	/** 纯激流模式快照(2026-10-10):巡航只减速不加速/无上限;接替保底只在中断重试期施加。 */
	/** 本踢周期(上次起踢以来)水平速度峰值 m/s(复盘遥测用)。 */
	private double kickHvPeak;
	/** 真踢累计次数(遥测用)。 */
	private int kickCount;
	/** 推力增益测量(1.3.4):上一发释放时的速度 / 自那以来的峰值(4Hz 采样外的全 tick 级)。 */
	private double lastReleaseHv = -1;
	private double impulsePeak = -1;
	/** 4Hz 速度采样节流。 */
	private long lastSpdAt;
	/** 接替单段记账(1.3.7):本段接替起点 ms/起点距目标格数(0=不在接替段);单段上限见
	 *  par.relayMaxEpisodeMs,恢复遥测(relay_off.episode_ms/covered)也用这两个值。 */
	private long relayEpisodeStart;
	private double relayEpisodeStartDist;
	/** 本发起踢时生效的踢间隔(A/B 实验分组键,遥测 ivl 用;1.3.17 起也可是人形抖动抽取值)。 */
	private long currentKickIvlMs;
	/** 本发蓄力时长(1.3.17 人形抖动;0=未抽取,用 par.riptideHoldMs 固定值)。startKick 时抽取。 */
	private long currentHoldMs;
	/**
	 * r10:起踢前这一拍预抽的蓄力时长(含恢复/入场档压缩)。出脚门的提前量用它,不用最大持握,
	 * 蓄力到点时客户端速度正好落在放行线附近,不再多蓄一段在谷底白等(2026-12-14)。
	 */
	private long plannedHoldMs;
	/** 人形抖动随机源(1.3.17;每控制器一个,无需种子——人形化本来就不追求可复现)。 */
	private final java.util.Random kickRng = new java.util.Random();
	/** 视线人形抖动(1.3.18):当前偏移与上次换值时刻;幅度由 par.kickLookJitterDeg 决定。 */
	private double lookJitterYaw;
	private double lookJitterPitch;
	private long lastLookJitterAt;
	private static final long LOOK_JITTER_MS = 250L;
	/** 辅助提速闩锁(1.3.18):跌破动态目标减迟滞带置位,补到 cruiseAssistTarget 清除。 */
	private boolean assistLatched;
	private long assistLatchedAt;
	/** 闩锁过冲量(格/拍):多补这么点以真正越过目标,避免卡在目标下方与衰减拉锯。 */
	private static final double ASSIST_OVERSHOOT = 0.5;   // 10 m/s
	/** 闩锁最长保持时间(ms)兜底:任何异常都不让辅助卡死在开启态。 */
	private static final long ASSIST_MAX_MS = 2000L;
	/** 服务器报价的新鲜期(ms):motion 包间隔实测中位 1.21s、p90 3.25s,超过 3s 没报价
	 *  视为服务器沉默(接替/风暴期典型),跟随式辅助静默,把这一段交还给接替保底。 */
	private static final long QUOTE_STALE_MS = 3000L;
	/** 最近一次踢循环完成释放的时刻(1.3.13 饥饿看门狗基准;0=本趟还没踢过)。 */
	private long lastKickReleaseAt;
	/** 本发窗口内是否施加过接替抬速(1.3.5):抬速会抬冲量假阳性,恢复判据要排除。 */
	private boolean liftSinceLastRelease;
	/** 真踢释放时刻 + par.kickCoastMs 之前为 coast 窗口(巡航直驱让行服务端动量)。 */
	private long coastUntil = -1;
	/** 巡航三叉戟视觉蓄力(纯本地:只调 LivingEntity.start/stopUsingItem,不发包)。 */
	private boolean fakeVisualActive;
	private long fakeVisualStart = -1;
	private long fakeVisualEnd = -1;
	/** 看门狗:30s 窗口锚点/起点(bot 用水平位移)。 */
	private Vec3 stallAnchor;
	private long stallWindowStart;
	private boolean stallTripped;
	/** 起飞三步态:请求跳起 → 离地发 START_FALL_FLYING 包 → 150ms 后点火一次。 */
	private boolean jumpRequested;
	private boolean startSent;
	/** 起飞点火时刻(滑翔展开后 +150ms;-1=未布防):到点由 consumeLaunchIgnite 消费。 */
	private long launchIgniteAt = -1;
	/** 首次注入起跳的时刻(0=未跳):离地失败 5s 兜底判失败,防空跳死循环。 */
	private long takeoffJumpAt;
	/** 起飞看门狗态。 */
	private float takeoffHealthAtStart = -1;
	private double takeoffPeakY = -1;
	private double takeoffStartY;
	private long lastProgressAt;
	private double lastProgressY;
	private int relaunchCount;
	/** 对准态(连续稳定 tick 计数)。 */
	private int alignStableTicks;
	/** 本趟小结（到达/中止时打一行 INFO，供速度/耗时复盘）：起点、峰值速度、已打印标记。 */
	private final double startX;
	private final double startZ;
	/** 辅助补速覆盖率：assistTicks / cruiseTicks。
	 * cruiseTicks 仅计进入水平决策的巡航 tick，coast 提前返回不计；
	 * 最大占比约束 assistTicks + relayTicks；减速、垂直保持和安全收尾不计。 */
	private final CruiseCoverageBudget speedCoverage;
	private long cruiseTicks;
	private long assistTicks;
	/** 接替期保底也算客户端写入(主人授权的唯一保底),单独记一笔便于区分。 */
	private long relayTicks;

	private final long flightStartAt = System.currentTimeMillis();
	private double peakMps;
	private boolean summaryLogged;
	/** 全阶段兜底「重展滑翔」的次数/上次日志时刻（巡航中触发会打断滑翔吃动量——速度下探的嫌疑源）。 */
	private int fallbackReopenCount;
	private long lastFallbackLogAt;
	/** 各阶段累计耗时(本趟小结用:定位「哪一段慢」)。 */
	private final long[] phaseMs = new long[Phase.values().length];
	private Phase timedPhase;
	private long timedPhaseAt = System.currentTimeMillis();
	/** 相位起点时刻 / 进、出巡航时的水平剩余距离（飞行中 ETA 与本趟小结落历史用）。 */
	private long phaseStartedAt = System.currentTimeMillis();
	private double cruiseEnterRemaining = -1;
	private double cruiseExitRemaining = -1;
	/** 下降心跳:上次打点时刻(每 1s 一行,看清「下降到底降了多少/指令值有没有生效」)。 */

	/** 上次下降心跳时的 y（NaN = 本趟还没打过）——「实测 N 格/s」靠它与本拍相减。 */

	/** 巡航速度采样(每 SPEED_SAMPLE_MS 一个,收尾时打成一行;定位「速度下探」用)。 */
	private static final long SPEED_SAMPLE_MS = 2000L;
	private final java.util.List<String> cruiseSamples = new java.util.ArrayList<>();
	private long lastSpeedSampleAt;
	/** 黑匣子：最近的关键事件（相位切换/落点/滑翔中断/重展/落地数据），异常收尾时一次性打出来。 */
	private final java.util.ArrayDeque<String> blackBox = new java.util.ArrayDeque<>();
	private boolean blackBoxDumped;

	public FlightController(Minecraft mc, GearCheck gear, BlockPos target, String mode) {
		this(mc, gear, target, mode, NO_Y);
	}

	public FlightController(Minecraft mc, GearCheck gear, BlockPos target, String mode, int specifiedY) {
		this.mc = mc;
		this.flightPlayer = mc.player;
		if (useOwner != null) useOwner.releaseKickUseKey();
		this.gear = gear;
		this.target = target;
		this.riptideMode = "riptide".equals(mode);
		this.specifiedY = specifiedY;
		this.par = FlightParams.current();
		this.currentCruisePitchDeg = this.par.kickReleasePitchDeg;
		this.speedCoverage = new CruiseCoverageBudget(par.maxCruiseOverridePercent);
		this.cruiseY = initialCruiseY(mc);
		long now = System.currentTimeMillis();
		FlightTelemetry.flightStart(riptideMode, FlightParams.sourceTag(), target.toShortString(), this.cruiseY,
				riptideMode ? "flight-cruise-test r27" : null, par);
		this.reArm = new KickReArm(now);
		this.kickAliveTimeoutMs = Math.max(KICK_ALIVE_TIMEOUT_MS,
				(long) par.cruiseKickIntervalMs * 2 + 400);
		this.ascendStart = now;
		this.cruiseStart = now;
		this.lastProgressAt = now;
		this.progressWindowStart = now;
		LocalPlayer p = mc.player;
		if (p != null) {
			this.lastProgressY = p.getY();
			this.progressStartDist = horizDist(p, target);
			this.startX = p.getX();
			this.startZ = p.getZ();
		} else {
			this.startX = target.getX() + 0.5;
			this.startZ = target.getZ() + 0.5;
		}
		dbg("[飞行] 控制器启动 mode=" + (riptideMode ? "riptide(激流)" : "firework(烟花)")
				+ " 目标=(" + target.getX() + "," + target.getZ() + ") cruiseY=" + cruiseY
				+ (p != null ? " 起点=(" + String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f", p.getX(), p.getY(), p.getZ()) + ")" : ""));
	}

	/** 调试输出(聊天不刷屏,只走日志文件;玩家可见信息走 LocalFlightManager.say)。 */
	static void dbg(String line) {
		if (DEBUG) System.out.println("[Oleda][flight] " + line);
	}

	/** 黑匣子记账（最多留 80 条，先进先出；不受 DEBUG 开关影响，异常收尾时才输出）。 */
	private void box(String line) {
		blackBox.addLast(String.format(java.util.Locale.ROOT, "%1$tT ", System.currentTimeMillis()) + line);
		while (blackBox.size() > 80) {
			blackBox.removeFirst();
		}
	}

	/**
	 * 本趟飞行小结（每次飞行一行 INFO，不受 DEBUG 开关影响）：用时 / 起点到目标直线距离 /
	 * 全程均速（含起降与步行，只作量级参考）/ **巡航峰值水平速度** / 调参来源。
	 * 峰值是判断「下发档有没有在起作用」的诚实指标：下发档纯激流峰值应在 200+ m/s
	 * 本地慢档保留自然冲量，巡航均速取决于真实释放、滑翔和环境，不实施固定速度上限。
	 */
	private void logSummary(String outcome) {
		if (summaryLogged) {
			return;
		}
		summaryLogged = true;
		long ms = Math.max(1, System.currentTimeMillis() - flightStartAt);
		double dist0 = Math.hypot(target.getX() + 0.5 - startX, target.getZ() + 0.5 - startZ);
		System.out.println(String.format(java.util.Locale.ROOT,
				"[Oleda][flight] 本趟小结(%s): 用时 %.0fs 直线 %.0f 格 均速 %.0f m/s 巡航峰值 %.0f m/s 参数=%s",
				outcome, ms / 1000.0, dist0, dist0 / (ms / 1000.0), peakMps, FlightParams.sourceTag()));
		System.out.println(String.format(java.util.Locale.ROOT,
				"[Oleda][flight] 阶段耗时: 升 %.1fs 巡 %.1fs 逼 %.1fs 降 %.1fs 走 %.1fs",
				phaseMs[Phase.ASCEND.ordinal()] / 1000.0, phaseMs[Phase.CRUISE.ordinal()] / 1000.0,
				phaseMs[Phase.APPROACH.ordinal()] / 1000.0, phaseMs[Phase.DESCEND.ordinal()] / 1000.0,
				phaseMs[Phase.WALK_TO_TARGET.ordinal()] / 1000.0));
		if (fallbackReopenCount > 0) {
			System.out.println("[Oleda][flight] 兜底重展滑翔合计 " + fallbackReopenCount + " 次");
		}
		if (takeoffAssistCount > 0) {
			System.out.println("[Oleda][flight] 起飞辅助启用合计 " + takeoffAssistCount + " 次");
		}
		if (!cruiseSamples.isEmpty()) {
			StringBuilder sb = new StringBuilder("[Oleda][flight] 巡航速度采样(每2s, m/s; T=三叉戟 F=烟花):");
			for (String s : cruiseSamples) {
				sb.append(' ').append(s);
			}
			System.out.println(sb);
		}
		finishTelemetry(outcome, ms, dist0, phaseMs);
		// 到达的航班落一笔 ETA 校准样本(2026-12-05):巡航均速(按里程加权)+ 各固定段耗时,
		// 按「服务器 + 模式 + 调参签名」存进本机历史。中止 / 应急的航班各段耗时没有代表性,不记。
		if (outcome.startsWith("ARRIVED")) {
			FlightEtaHistory.recordArrival(riptideMode, new FlightEtaHistory.Sample(
					FlightTimeline.secondsSinceOrder(flightStartAt),
					phaseMs[Phase.ASCEND.ordinal()] / 1000.0, phaseMs[Phase.CRUISE.ordinal()] / 1000.0,
					phaseMs[Phase.APPROACH.ordinal()] / 1000.0, phaseMs[Phase.DESCEND.ordinal()] / 1000.0,
					phaseMs[Phase.WALK_TO_TARGET.ordinal()] / 1000.0,
					cruiseEnterRemaining >= 0 && cruiseExitRemaining >= 0
							? Math.max(0, cruiseEnterRemaining - cruiseExitRemaining) : -1,
					cruiseExitRemaining));
		}
		FlightTimeline.finish(outcome);
	}

	/** 中断可能绕过正常相位收尾。只结束本段遥测，分段时长在副本中补齐。 */
	void finishInterruptedProbe(String reason) {
		if (summaryLogged || !riptideMode || !FlightTelemetry.probeEnabled()) return;
		long now = System.currentTimeMillis();
		long[] elapsed = phaseMs.clone();
		Phase last = timedPhase == null ? Phase.ASCEND : timedPhase;
		elapsed[last.ordinal()] += Math.max(0, now - timedPhaseAt);
		double distance = Math.hypot(target.getX() + 0.5 - startX, target.getZ() + 0.5 - startZ);
		finishTelemetry(reason, Math.max(1, now - flightStartAt), distance, elapsed);
	}

	private void finishTelemetry(String outcome, long ms, double distance, long[] elapsed) {
		FlightTelemetry.probeTicks(probe.drain());
		FlightTelemetry.assistCoverage(assistTicks, relayTicks, cruiseTicks,
				par.maxCruiseOverridePercent, speedCoverage.deniedTicks());
		FlightTelemetry.flightEnd(outcome, ms, distance, peakMps, elapsed, cruiseSamples);
	}

	/** 异常收尾（死亡/应急/失败）时把黑匣子整段打出来——每次飞行只打一次，用于复盘「有概率摔死」。 */
	void dumpBlackBox(String why) {
		if (blackBoxDumped) {
			return;
		}
		blackBoxDumped = true;
		System.out.println("[Oleda][flight] ===== 黑匣子 (" + why + ") =====");
		for (String s : blackBox) {
			System.out.println("[Oleda][flight]  " + s);
		}
		System.out.println("[Oleda][flight] ===== 黑匣子结束 =====");
	}

	/** 巡航高度:取当前生效调参表(已应用服务器参数时使用服务器配置,否则使用默认参数)。 */
	public static int cruiseYFor(Minecraft mc) {
		FlightParams p = FlightParams.current();
		String dimensionPath = mc.level == null ? "" : mc.level.dimension().identifier().getPath();
		return cruiseYForDimension(p, dimensionPath);
	}

	static int cruiseYForDimension(FlightParams p, String dimensionPath) {
		if (dimensionPath != null && dimensionPath.contains("nether")) return (int) p.cruiseYNether;
		if (dimensionPath != null && dimensionPath.contains("end")) return (int) p.cruiseYEnd;
		return (int) p.cruiseYOverworld;
	}

	/**
	 * 巡航高度（用户口径 2026-09-26：「每趟都真的飞到 650」）——**直接取调参表里的巡航高度**，
	 * 主世界 / 下界 / 末地各一个值，服务器下发优先
	 * （{@code cruiseYOverworld} / {@code cruiseYNether} / {@code cruiseYEnd}）。
	 *
	 * <p>这里原先有一层「近程低巡航」：按距离只抬 {@code 50 + (距离-144) * 0.26}（上限 140），
	 * 也就是只飞到**目标上方一点点**，为的是砍下降距离（下降曾是固定开销的第二大头）。
	 * 用户 2026-09-26 改口径，那套按距离的压低**整段删掉**：一律爬满巡航高度，
	 * 用爬升换「全程在地形之上 —— 不触发前视守卫、不擦树擦墙」，巡航段也因此完全跑在
	 * 低空气流之外，速度曲线更稳。
	 *
	 * <p>唯一的例外是 {@code target.y + 60} 这道地板：目标本身比巡航高度还高时
	 * （高空建筑、下界顶部），必须仍然飞到它上方，否则没法从上方进场降落。
	 */
	private int initialCruiseY(Minecraft mc) {
		int base = cruiseYFor(mc);
		return Math.max(target.getY() + 60, base);
	}

	/**
	 * 地形前视守卫(巡航每 0.5s 一次):沿航向采几个高度图点,前方地形高过巡航带就抬巡航高度。
	 * 这是「低巡航」能安全落地的前提——没有它,短途低飞可能一头撞进山体
	 * （巡航直驱 8 格/拍,撞上就是一击 ~77 点,见文档「已知未改」）。
	 * 未加载区块跳过（客户端前方区块会先于玩家到达而载入）。
	 */
	private void guardTerrainAhead(LocalPlayer p, long now, double distXz) {
		// 150ms 一次（原 500ms）：巡航直驱 250 m/s = 每 500ms 走 125 格，而前视只有 144 格 ——
		// 等于「看见山时只剩一格多点拍的反应距离」。压到 150ms 后反应距离 ≈ 37 格起步，
		// 足够把巡航高度抬起来（爬 50 格约 0.43s）。代价只是几次高度图查询。
		if (mc.level == null || now - lastTerrainCheckAt < 150L) return;
		lastTerrainCheckAt = now;
		double dx = target.getX() + 0.5 - p.getX();
		double dz = target.getZ() + 0.5 - p.getZ();
		double d = Math.max(0.01, Math.sqrt(dx * dx + dz * dz));
		double nx = dx / d, nz = dz / d;
		int band = (int) Math.max(5.0, par.cruiseBandBlocks);
		int floor = cruiseY - band;
		int need = cruiseY;
		for (int step : TERRAIN_LOOKAHEAD) {
			if (step > distXz + 40) break;                 // 只看到目标附近为止
			int x = (int) Math.floor(p.getX() + nx * step);
			int z = (int) Math.floor(p.getZ() + nz * step);
			BlockPos bp = new BlockPos(x, p.getBlockY(), z);
			if (!mc.level.hasChunkAt(bp)) continue;
			int h = mc.level.getHeight(
					net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
			if (h + TERRAIN_CLEAR_MARGIN > floor) {
				int candidate = h + TERRAIN_ABOVE + band;
				if (candidate > need) need = candidate;
			}
		}
		if (need > cruiseY) {
			box("[巡航] 前方地形抬高 → 巡航高度 " + cruiseY + " → " + need + " @ " + fmtPos(p));
			cruiseY = need;
		}
	}

	/** 前视采样距离(格)与地形余量。 */
	private static final int[] TERRAIN_LOOKAHEAD = {32, 64, 96, 144};
	/** 顶点高出巡航带这么多就抬高度、抬高到地形之上多少。 */
	private static final int TERRAIN_CLEAR_MARGIN = 25;
	private static final int TERRAIN_ABOVE = 45;
	private long lastTerrainCheckAt;

	/** 应急检测隔拍做一次(用户 2026-12-12 定:频率只降一半,不能再低)。每趟飞行新建控制器,所以首拍一定检测。 */
	private boolean emergencyCheckThisTick;

	/** 每 tick 推进。返回当前 phase;EMERGENCY/ARRIVED/FAILED 为终态。 */
	public Phase tick(long now) {
		pace.onTickStart(System.nanoTime()); // r9d 节拍遥测(只记录)
		probe.blocked = null;
		LocalPlayer p = mc.player;
		if (p == null || p != flightPlayer) {
			releaseKickUseKey();
			if (walkStarted) endWalk(); // 步行段的 Baritone/无限落差必须在所有终局路径收尾
			phase = Phase.FAILED;
			message = "玩家不存在";
			return phase;
		}
		// 应急检测:耐久 5% / 烟花 <5 —— 全阶段含降落段(bot 红线即停原则)。
		// 一次检测要扫完整个背包,所以隔拍测一次(频率只降这一半),代价是最多晚一拍发现。
		emergencyCheckThisTick = !emergencyCheckThisTick;
		String emergency = emergencyCheckThisTick ? gear.emergencyReason(p) : null;
		if (emergency != null) {
			if (walkStarted) endWalk();
			phase = Phase.EMERGENCY;
			message = emergency;
			box("[终局] EMERGENCY: " + emergency + " @ " + fmtPos(p) + (p.isFallFlying() ? " 滑翔中" : " 未滑翔"));
			dumpBlackBox("EMERGENCY " + emergency);
			return phase;
		}
		// 死亡/复活:任何阶段直接失败(safeStop 由管理器兜底)
		if (p.isDeadOrDying()) {
			if (walkStarted) endWalk();
			phase = Phase.FAILED;
			message = "玩家死亡";
			box("[终局] 玩家死亡 @ " + fmtPos(p) + " 高度差=" + (p.getY() - target.getY())
					+ (p.isFallFlying() ? " 滑翔中" : " 未滑翔"));
			dumpBlackBox("玩家死亡");
			return phase;
		}
		// 飞行中自动换翅(bot 同款 2s 巡检):胸上翅 ≤15% 且有更耐用的备件 → 换装 + 重展翼。
		// 放在应急/死亡之后(5% 硬线优先,该降落时不再换);只在上升/巡航/逼近段,
		// 降落段不换 —— 换装瞬间有一拍收翼,低空会掉高(ElytraSwap 内部另有离地净空门)。
		if (phase == Phase.ASCEND || phase == Phase.CRUISE || phase == Phase.APPROACH) {
			ElytraSwap.tick(p);
		}
		// 无伤降落兜底(2026-09-23):任何阶段在空中、未滑翔、已下落 >2.5 格 → 立即重展鞘翅。
		// 原版机制:展开滑翔会清零 fallDistance —— 只要在触地前重新滑翔就无摔落伤害。
		// 死因背景:滑翔守护原先只有 CRUISE 一处(watchElytraClosed),APPROACH/DESCEND 没有;
		// 俯冲途中滑翔被服务器取消(撞地形/失速)后没有任何人重展,一路自由落体到地面——
		// 带 y 的降落要从巡航高度直降 200+ 格,一旦中断必死(2026-09-22 23:09 三连死的现场)。
		// 限流 200ms(与既有守护共用一个计时器),不做次数上限:宁可多拍几次也不摔。
		if (!p.onGround() && !p.isFallFlying() && !p.isInWater()
				&& p.fallDistance > 2.5f && p.getDeltaMovement().y < -0.1) {
			if (now - lastReopenAt > 200) {
				lastReopenAt = now;
				p.startFallFlying();
				p.connection.send(new ServerboundPlayerCommandPacket(p,
						ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
				fallbackReopenCount++;
				FlightTelemetry.reopen(p.fallDistance, phase.name(), p.getY(), fallbackReopenCount);
				box("[兜底] 未滑翔下落 fallDistance=" + String.format(java.util.Locale.ROOT, "%.1f", p.fallDistance)
						+ " → 重展鞘翅 @ " + fmtPos(p) + " 阶段=" + phase);
				// 同时打一行实时日志(限流 1s):巡航中若频繁出现,就是速度下探的源头之一
				if (now - lastFallbackLogAt > 1000) {
					lastFallbackLogAt = now;
					System.out.println("[Oleda][flight] 兜底重展滑翔 第 " + fallbackReopenCount
							+ " 次 阶段=" + phase + " fallDistance="
							+ String.format(java.util.Locale.ROOT, "%.1f", p.fallDistance));
				}
			}
		}
		// 激流存活观测:本服激流是自定义附魔、客户端零预测 —— 服务端结算与否只有 spin 旗
		// 这一个诚实信号(见 stopKick 注释)。每 tick 一次布尔读,廉价;状态机只吃进程内时间。
		// 恢复(含暂停中迟到到达的 spin)立即作废暂停并把踢节拍拉回当下,不等原截止时刻。
		if (riptideMode && p.isAutoSpinAttack()) {
			int wasAttempt = reArm.attempt();
			if (reArm.noteAlive(now)) {
				lastKickAt = now - (long) par.cruiseKickIntervalMs;
				dbg("[踢] spin 旗恢复:服务端重新开始结算");
				relayOffTelemetry("spin", wasAttempt, p, now);
			}
		}
		// r9:速度包带着推力跳上来也是「服务端在结算」的证据(连踢后 spin 旗可能沉默、滞后)
		if (riptideMode && serverBoostSeen) {
			serverBoostSeen = false;
			int wasAttempt = reArm.attempt();
			if (reArm.noteAlive(now)) {
				dbg("[踢] 速度包推力到账:服务端在结算");
				relayOffTelemetry("motion", wasAttempt, p, now);
			}
		}
		// 阶段退出保险:蓄力/视觉蓄力中却已离开巡航/上升段(转应急/失败等)必须释放,防 using 残留
		if ((kicking || fakeVisualActive) && phase != Phase.CRUISE && phase != Phase.ASCEND) stopKick(p);
		// 校正和释放可能在同一拍。先切恢复档，保留已经蓄好的时间。
		if (phase == Phase.CRUISE) consumeServerCorrection(p, now);
		// 蓄力时长全局兜底:hold 只写在巡航踢循环里,起飞点火踢(ASCEND 段)也要有人管。
		// 注意:这里不重打 lastKickAt(起踢时已打戳),巡航踢间隔从起踢起算,真 0.8s 一轮;
		// 若在此重打,间隔会从释放起算,实际变成 2.1s(〇.9.28 日志实证过的坑)。
		// 1.3.17:蓄力时长支持人形抖动(startKick 抽取;0=未抽取回退 par.riptideHoldMs)。
		long holdLimitMs = currentHoldMs > 0 ? currentHoldMs : (long) par.riptideHoldMs;
		boolean chargeComplete = kicking && (phase == Phase.ASCEND && riptideMode
				? takeoffChargeGate.canRelease(now, p.getTicksUsingItem())
				: !takeoffChargeGate.reservedForEntry()
						&& TridentReleasePolicy.mayRelease(now - kickStartedAt, holdLimitMs, p.getTicksUsingItem()));
		// r8 巡航出脚门:蓄力期满但门没开就继续蓄(松手条件见 CruiseKickGate,最多再蓄
		// MAX_EXTRA_HOLD_MS)。俯仰取当前视线:服务端结算用的是它上一拍收到的 look。
		if (chargeComplete && kicking && phase == Phase.CRUISE && riptideMode
				&& now - kickStartedAt < holdLimitMs + CruiseKickGate.MAX_EXTRA_HOLD_MS) {
			Vec3 gateVel = p.getDeltaMovement();
			double gateHv = Math.hypot(gateVel.x, gateVel.z) * 20.0;
			// r9:连踢档只看攒了几脚;r8 出脚门才看落点
			boolean gateOpen = burstKick
					? cruiseBurst.allowsKick(now, cruiseGate.pending(), gateHv)
					: cruiseGate.allowsRelease(now, gateHv, gateVel.y * 20.0, p.getXRot());
			if (!gateOpen) {
				probe.blocked = burstKick ? "burst_release" : "gate_release";
				chargeComplete = false;
			}
		}
		// 使用态被清除后，实际使用拍数永远到不了 10。上升和巡航都要解除蓄力锁。
		if (kicking && riptideMode && (phase == Phase.CRUISE || phase == Phase.ASCEND)
				&& now - kickStartedAt >= 150 && !isTridentUse(p)) {
			stopKick(p, false);
			lastKickAt = now - (currentKickIvlMs > 0 ? currentKickIvlMs : (long) par.cruiseKickIntervalMs);
		}
		if (kicking && kickStartedAt > 0 && chargeComplete) {
			stopKick(p, true);
		}
		Phase before = phase;
		if (timedPhase != phase) {
			phaseMs[timedPhase == null ? phase.ordinal() : timedPhase.ordinal()] += now - timedPhaseAt;
			timedPhaseAt = now;
			timedPhase = phase;
		}
		switch (phase) {
			case ASCEND -> tickAscend(p, now);
			case CRUISE -> tickCruise(p, now);
			case APPROACH -> tickApproach(p);
			case DESCEND -> tickDescend(p);
			case WALK_TO_TARGET -> tickWalkToTarget(p, now);
			default -> { /* 终态 */ }
		}
		if (phase != Phase.CRUISE && cruiseRecovery.active()) {
			logCruiseRecoveryEnd(cruiseRecovery.cancel(), p, now);
		}
		if (phase != Phase.CRUISE && cruiseEntry.active()) {
			logCruiseEntryEnd(cruiseEntry.cancel(), p, now);
		}
		// 离开步行段(到达/失败/应急/任何转出):立刻还原 Baritone 无限落差并取消寻路
		if (walkStarted && phase != Phase.WALK_TO_TARGET) {
			endWalk();
		}
		Vec3 vNow = p.getDeltaMovement();
		double mpsNow = Math.hypot(vNow.x, vNow.z) * 20.0;
		if (riptideMode && (before == Phase.CRUISE || phase == Phase.CRUISE)) {
			cruiseMetrics.sample(now, mpsNow, cruiseRecovery.active());
		}
		if (riptideMode && (before == Phase.ASCEND || before == Phase.CRUISE) && FlightTelemetry.probeEnabled()) {
			// 入场这一拍先于 startCruiseEntry，离场这一拍仍是 CruiseMetrics 的右端点。
			String stage = probeStage();
			if (before == Phase.ASCEND && phase == Phase.CRUISE) stage = "entry";
			if (phase == Phase.ASCEND && !kicking) probe.blocked = ascentWait(p, now);
			probe.tick(now, p, stage, mpsNow, horizDist(p, target), cruiseY, kickCount,
					kicking ? kickStartedAt : -1, currentHoldMs, cruiseGate.pending(), cruiseBurst.limit(now), par);
		}
		if (phase != before) {
			// ETA 校准:记下相位起点;进 / 出巡航时的水平剩余距离之差 = 巡航段推进了多少(小结落历史用)。
			phaseStartedAt = now;
			if (phase == Phase.CRUISE) {
				cruiseEnterRemaining = horizDist(p, target);
				startCruiseEntry(p, now);
			}
			if (before == Phase.CRUISE) {
				cruiseExitRemaining = horizDist(p, target);
				if (riptideMode) {
					String metrics = cruiseMetrics.summary(cruiseEnterRemaining - cruiseExitRemaining);
					FlightTelemetry.op("cruise_summary", metrics);
					System.out.println("[Oleda][flight] r27 巡航 " + metrics);
				}
			}
			// 全流程分段计时:飞行中各相位(与 LocalFlightManager 的起飞前段接力)
			switch (phase) {
				case ASCEND -> FlightTimeline.mark("上升");
				case CRUISE -> FlightTimeline.mark("巡航");
				case APPROACH -> FlightTimeline.mark("逼近");
				case DESCEND -> FlightTimeline.mark("下降");
				case WALK_TO_TARGET -> FlightTimeline.mark("步行(寻路)");
				case ARRIVED -> FlightTimeline.mark("到达");
				default -> { }
			}
			dbg("[阶段] " + before + " → " + phase + (message.isBlank() ? "" : " | " + message)
					+ " @ " + fmtPos(p));
			box("[阶段] " + before + " → " + phase + (message.isBlank() ? "" : " | " + message)
					+ " @ " + fmtPos(p) + (p.isFallFlying() ? " 滑翔中" : " 未滑翔"));
			if (phase == Phase.ARRIVED || phase == Phase.EMERGENCY || phase == Phase.FAILED) {
				// 终局这一拍:把**当前相位**还没结算的时长先补上。
				// 相位耗时的记账发生在「下一拍的开头」，而终态不再有下一拍 ——
				// 于是最后一整段（例如降落 3.3s）永远进不了 phaseMs：
				// 日志里就是「降 0.0s」，而全流程分段却明明写着 下降 3.3s（2026-09-24 效率分析抓出）。
				if (timedPhase != null && timedPhase != phase) {
					phaseMs[timedPhase.ordinal()] += now - timedPhaseAt;
					timedPhase = phase;
					timedPhaseAt = now;
				}
				logSummary(phase + (message.isBlank() ? "" : " " + message));
			}
			if (phase == Phase.FAILED) {
				dumpBlackBox("FAILED " + message);
			}
		}
		// 巡航峰值采样(本趟小结用;垂直不动它,只吃水平分量)
		if (mpsNow > peakMps) {
			peakMps = mpsNow;
		}
		// 巡航段每 2s 采一个速度样本(收尾打成一行:250 250 132 250 …)
		if (phase == Phase.CRUISE && now - lastSpeedSampleAt >= SPEED_SAMPLE_MS) {
			lastSpeedSampleAt = now;
			// 主手物品标记(用户 2026-09-24 口径「写一个主手物品校验」):
			// T=三叉戟 F=烟花 ?=其它 —— 采样行里直接看得出巡航时手上拿的是什么。
			ItemStack mainNow = p.getMainHandItem();
			String tag = mainNow.is(Items.TRIDENT) ? "T"
					: mainNow.is(Items.FIREWORK_ROCKET) ? "F" : "?";
			cruiseSamples.add(Math.round(mpsNow) + tag);
		}
		// 服务器校正/位置跳变观测(1.3.2,诊断「硬停」):tick 间实际位移与速度严重不符
		// (瞬移/被拽回/被位置纠正)→ 记一条遥测(限流 250ms)。硬停成因(服务器校正 vs 其他)靠它定位。
		if (lastTickPos != null) {
			Vec3 dj = p.position().subtract(lastTickPos);
			double moved = dj.length();
			double vlen = vNow.length();
			double dot = dj.x * vNow.x + dj.y * vNow.y + dj.z * vNow.z;
			if (now - lastPosJumpAt > 250
					&& (moved > Math.max(8.0, vlen * 2 + 3) || (vlen > 1.5 && dot < -vlen * 1.5))) {
				lastPosJumpAt = now;
				FlightTelemetry.posJump(dj.x, dj.y, dj.z, moved, vlen, phase.name(), p.getX(), p.getZ(),
						pace.mark(System.nanoTime())); // r9d
			}
		}
		lastTickPos = p.position();
		tickTelemetry(p, now);
		return phase;
	}

	// ── 起飞三步 ───────────────────────────────────────────────────────────

	/** 由 LocalFlightManager 在装备/对准就绪后调用:启动三步起飞。 */
	public boolean ignite() {
		LocalPlayer p = mc.player;
		if (p == null) return false;
		// bot L1543-1547:主手闸——点火前主手必须就绪(激流=三叉戟),否则失败不烧弹跳预算
		if (riptideMode) {
			ItemStack main = p.getMainHandItem();
			if (main.isEmpty() || !main.is(Items.TRIDENT)) {
				int slot = findTridentSlot(p);
				if (slot < 0) {
					message = "三叉戟不在背包";
					return false;
				}
				swapToSlot(p, slot);
			}
		}
		takeoffCenterX = Math.floor(p.getX()) + 0.5;
		takeoffCenterZ = Math.floor(p.getZ()) + 0.5;
		ascendStart = System.currentTimeMillis();
		takeoffHealthAtStart = p.getHealth();
		takeoffPeakY = p.getY();
		takeoffStartY = takeoffPeakY;
		takeoffKickAttemptCount = 0;
		takeoffReleaseCount = 0;
		takeoffMotionVy = 0;
		takeoffReleaseAt = 0;
		takeoffUnansweredRetries = 0;
		lastProgressAt = System.currentTimeMillis();
		lastProgressY = p.getY();
		// 站位已由管理器对准。垂直朝向与物品交接、首脚蓄力并行。
		faceTowardsDeg(p, target.getX() + 0.5, target.getZ() + 0.5,
				riptideMode ? TridentReleasePolicy.launchPitchDegrees() : -35d);
		if (riptideMode) {
			launchIgniteAt = ascendStart;
			jumpRequested = false;
			startSent = false;
			// 主手就绪且本地空闲时，对准完成当拍就开始清理旧使用态，仍等完整交接窗口。
			if (p.onGround() && !p.isUsingItem() && p.getMainHandItem().is(Items.TRIDENT) && mc.gameMode != null) {
				launchIgniteAt = -1;
				launchIgnite(p);
			}
		} else {
			jumpRequested = true;
			startSent = false;
			launchIgniteAt = -1;
		}
		takeoffJumpAt = 0;
		return true;
	}

	/**
	 * 起飞三步物理泵(每 tick 由 LocalFlightManager 调用):
	 * ① 地面请求起跳 → 直接注入 vel.y 模拟跳跃(0626 根因:END_CLIENT_TICK 写在 tick 末尾,
	 *    写 keyPresses.jump 会被下一 tick ClientInput.tick() 重建覆盖,按键注入永远无效=站桩 15s);
	 * ② 离地未滑翔 → 显式发 START_FALL_FLYING 包并布防点火时刻;
	 * ③ 滑翔已展开 → 起飞三步完成。
	 * 全程不碰玩家输入(用户 2026-09-03 拍板:不屏蔽输入)。
	 * 返回 true=本 tick 执行了起跳(仅用于日志)。
	 */
	public boolean consumeJump() {
		LocalPlayer p = mc.player;
		if (p == null) { jumpRequested = false; return false; }
		if (p.isFallFlying()) {
			jumpRequested = false;
			startSent = true;
			return false;
		}
		if (!p.onGround() && !startSent) {
			// 已离地:显式发滑翔展开包。startFallFlying() 只设客户端标志不发包——
			// 必须补 ServerboundPlayerCommandPacket,否则服务器不知道滑翔已展开。
			p.startFallFlying();
			p.connection.send(new ServerboundPlayerCommandPacket(p,
					ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
			startSent = true;
			// 烟花模式:滑翔展开 150ms 后点一根;激流模式不空中点火(地面蓄力已弹射,
			// 巡航蓄力循环接管后续推进)
			if (!riptideMode) launchIgniteAt = System.currentTimeMillis() + 150;
			return false;
		}
		if (TakeoffChargeGate.shouldUseJumpFallback(riptideMode, p.onGround(), launchIgniteAt, kicking)) {
			// 模拟跳跃兜底:点火窗口已过且不在蓄力中仍未离地,逐 tick vy=0.42 起跳。
			// 蓄力按住期间不跳——保持接地静止,与手动蓄力起飞的姿势一致。
			if (takeoffJumpAt == 0) takeoffJumpAt = System.currentTimeMillis();
			Vec3 v = p.getDeltaMovement();
			p.setDeltaMovement(v.x, 0.42, v.z);
			jumpRequested = false;
			return true;
		}
		return false;
	}

	/** 起飞点火一次性标记:到时即返回 true(滑翔展开 150ms 后点烟花,两模式统一)。 */
	public boolean consumeLaunchIgnite() {
		if (launchIgniteAt < 0) return false;
		if (System.currentTimeMillis() < launchIgniteAt) return false;
		launchIgniteAt = -1;
		return true;
	}

	/** 起飞三步输入注入窗口是否仍需要(jump 未完成或点火时刻未到)。 */
	public boolean isTakeoffInputActive() {
		return jumpRequested || launchIgniteAt >= 0 || !startSent;
	}

	/** ignite() 后、三步尚未完成的过渡态判断(管理器兜底用)。 */
	public boolean isTakeoffPending() {
		// 0905:!startSent 也算 pending——地面跳被消费的当 tick 输入分支就关掉的话,
		// 永远走不到「离地→发鞘翅包→安排点火」(日志实证:点火从未触发、0 次 [踢])。
		return jumpRequested || !startSent || launchIgniteAt >= 0;
	}

	/** 激流从地面垂直蓄力，烟花等滑翔展开再点火。 */
	public void launchIgnite(LocalPlayer p) {
		if (riptideMode) {
			p.setXRot(TridentReleasePolicy.launchPitchDegrees());
			ItemStack main = p.getMainHandItem();
			if (main.isEmpty() || !main.is(Items.TRIDENT)) {
				// bot L1543-1547:主手不就绪直接失败,不烧弹跳预算
				phase = Phase.FAILED;
				message = "起飞点火时三叉戟不在主手";
				return;
			}
			startKick(p, System.currentTimeMillis());
		} else if (p.isFallFlying()) {
			// 只在滑翔已展开时点:把鞘翅带离地面(bot fireOneFirework 起飞语义)
			fireOneFirework(p, System.currentTimeMillis());
		}
	}

	// ── 起飞看门狗(bot L1637-1706) ─────────────────────────────────────────

	/** ASCEND 段的起飞守护:弹跳回落 / 5s 停滞 / 掉血。仅未进巡航时有效。 */
	private void tickTakeoffWatchdog(LocalPlayer p, long now) {
		// 0626:停滞/弹跳只在"已展开滑翔却爬不动"时判定。未离地/展开前的起跳准备期
		// (consumeJump 物理泵逐 tick 驱动)不计入——否则站桩期会被误判弹跳/停滞重试风暴。
		if (!p.isFallFlying()) {
			// 0905:注入起跳 5s 仍未离地(未滑翔)→ 直接判失败,防空跳死循环
			if (takeoffJumpAt > 0 && now - takeoffJumpAt > 5000 && p.onGround()) {
				phase = Phase.FAILED;
				message = "起飞无法离地(注入跳 5s 未离地)";
			}
			return;
		}
		double y = p.getY();
		if (y > takeoffPeakY) takeoffPeakY = y;
		// 5s 停滞:展开滑翔后 y 涨 <3 → 重试 ≤2 次 → 失败
		if (now - lastProgressAt > TAKEOFF_STALL_MS) {
			if (y - lastProgressY < 3) {
				if (relaunchCount < RELAUNCH_MAX) {
					relaunchCount++;
				// 重新给一次弹射(重设起飞阶段:离地+重新展开+点火)
				jumpRequested = false;
				startSent = false;
				takeoffJumpAt = 0;
				lastProgressAt = now;
				lastProgressY = y;
				return;
				}
				phase = Phase.FAILED;
				message = "起飞停滞(5s 内 y 涨幅不足)";
				return;
			}
			lastProgressAt = now;
			lastProgressY = y;
		}
		// 掉血保护:起飞过程中血量掉 ≥2 颗即中止(bot L1654-1661)
		if (takeoffHealthAtStart > 0 && p.getHealth() < takeoffHealthAtStart - TAKEOFF_HEALTH_DROP) {
			phase = Phase.FAILED;
			message = "起飞掉血,中止保命";
		}
	}

	// ── 上升 ───────────────────────────────────────────────────────────────

	private void tickAscend(LocalPlayer p, long now) {
		takeoffPeakY = Math.max(takeoffPeakY, p.getY());
		boolean takeoffAssisting = applyTakeoffFallAssist(p);
		if (!takeoffAssisting && !p.onGround()
				&& AscentRecovery.shouldLand(takeoffStartY, takeoffPeakY, p.getY(), p.getDeltaMovement().y)) {
			phase = Phase.FAILED; // The abort path uses the slow glide guard without starting a restock job.
			message = "起飞上升中出现高速回落";
			box("[起飞保护] 峰值Y=" + takeoffPeakY + " 巡航Y=" + cruiseY + " vy=" + p.getDeltaMovement().y
					+ " 滑翔=" + p.isFallFlying() + " @ " + fmtPos(p));
			dumpBlackBox(message);
			return;
		}
		if (now - ascendStart > ASCEND_TIMEOUT_MS) {
			phase = Phase.FAILED;
			message = "上升超时";
			return;
		}
		// 起飞看门狗(停滞/掉血)只在滑翔展开后评估;展开前由 consumeJump 物理泵驱动
		tickTakeoffWatchdog(p, now);
		if (phase != Phase.ASCEND) return;
		boolean unanswered = riptideMode
				&& TakeoffChargeGate.responseTimedOut(takeoffReleaseAt, now, takeoffMotionVy);
		if (unanswered && !kicking && launchIgniteAt < 0
				&& takeoffUnansweredRetries < TakeoffChargeGate.MAX_UNANSWERED_RETRIES) {
			double observedVy = takeoffMotionVy;
			takeoffUnansweredRetries++;
			FlightTelemetry.op("takeoff_retry", String.format(java.util.Locale.ROOT,
					"releases=%d retry=%d vy=%.1f", takeoffReleaseCount,
					takeoffUnansweredRetries, observedVy));
			takeoffReleaseAt = 0;
			takeoffMotionVy = 0;
		}
		double dy = cruiseY - p.getY();
		if (dy <= TakeoffChargeGate.ENTRY_TOLERANCE) {
			if (kicking && !takeoffChargeGate.reservedForEntry()) return;
			phase = Phase.CRUISE;
			cruiseStart = now;
			stallAnchor = p.position();
			stallWindowStart = now;
			message = "进入巡航";
			return;
		}
        if (riptideMode) {
            // Elytra physics otherwise turns the residual horizontal impulse into sideways
            // drift while the next trident charges. Keep the scanned column, preserve real vy.
            p.setXRot(-90f);
            Vec3 velocity = p.getDeltaMovement();
            p.setDeltaMovement(VerticalTakeoff.correction(takeoffCenterX - p.getX()), velocity.y,
                    VerticalTakeoff.correction(takeoffCenterZ - p.getZ()));
            // Ascend only from server-settled trident impulses; never synthesize takeoff velocity.
			takeoffChargeGate.observeClimb(velocity.y);
			if (kicking || launchIgniteAt >= 0 || !takeoffChargeGate.canBeginNext(now, p.tickCount)
					|| TakeoffChargeGate.awaitingMotion(takeoffReleaseAt, now, takeoffMotionVy,
							dy, par.ascentStopMarginBlocks)) return;
			if (TakeoffChargeGate.shouldStartNextAscentKick(dy, par.ascentStopMarginBlocks,
							velocity.y, (long) par.takeoffHoldMs, par.cruiseBandBlocks)) {
				if (!p.getMainHandItem().is(Items.TRIDENT)) {
					phase = Phase.FAILED;
					message = "上升时三叉戟不在主手";
					return;
				}
				startKick(p, now);
				if (kicking && dy <= par.ascentStopMarginBlocks) {
					FlightTelemetry.op("takeoff_topup", String.format(java.util.Locale.ROOT,
							"dy=%.1f vy=%.2f coast_rise=%.1f", dy, velocity.y,
							TakeoffChargeGate.projectedRise(velocity.y, -1)));
				}
			} else if (takeoffMotionVy > 0.01 && p.isFallFlying() && !p.isUsingItem()
					&& TakeoffChargeGate.canReachEntrySoon(dy, velocity.y)
					&& horizDist(p, target) > Math.max(500, par.approachRadius)
					&& p.getMainHandItem().is(Items.TRIDENT)) {
				startKick(p, now);
				if (kicking) {
					takeoffChargeGate.reserveForEntry();
					FlightTelemetry.op("cruise_entry_precharge", String.format(java.util.Locale.ROOT,
							"n=%d dy=%.2f vy=%.2f", kickCount, dy, velocity.y * 20.0));
				}
			}
			return;
		}
		// 地面蓄力按住期间保持接地静止(与手动蓄力起飞姿势一致),不做 vy 注入
		if (kicking && p.onGround()) return;
		// bot 语义:上升靠 velocityUpRate 注入(bot L64-69,0.6/剩 100 格 0.15)。
		// 起飞后纯 vel.y 注入爬升;空中补踢方向敏感易乱飞(0524 教训),蓄力循环只在巡航段跑。
		double upRate = dy <= par.ascendSlowdownRemaining ? par.ascendUpRateSlow : par.ascendUpRate;
		Vec3 cur = p.getDeltaMovement();
		p.setDeltaMovement(cur.x, cur.y + upRate, cur.z);
		p.setXRot(-35f);
	}

	/**
	 * 低 TPS 下服务器可能漏结算相邻激流释放。只有先确认约 4 格真实爬升，
	 * 再出现 2.5–12 格短暂回落且垂直速度向下时，才把垂直速度托到一次跳跃冲量。
	 * 该方法只由 ASCEND 调用，绝不影响巡航、逼近或降落。
	 */
	private boolean applyTakeoffFallAssist(LocalPlayer p) {
		Vec3 velocity = p.getDeltaMovement();
		boolean bootstrap = TakeoffFallAssist.shouldBootstrap(riptideMode, phase == Phase.ASCEND,
				takeoffReleaseCount, takeoffStartY, takeoffPeakY);
		boolean fallAssist = TakeoffFallAssist.shouldApply(riptideMode, phase == Phase.ASCEND,
				p.onGround(), takeoffStartY, takeoffPeakY, p.getY(), velocity.y);
		if (!bootstrap && !fallAssist) {
			takeoffAssistActive = false;
			return false;
		}
		double assistedVy = bootstrap
				? TakeoffFallAssist.bootstrapVerticalVelocity()
				: TakeoffFallAssist.assistedVerticalVelocity(velocity.y);
		if (bootstrap || assistedVy > velocity.y) {
			p.setDeltaMovement(velocity.x, assistedVy, velocity.z);
		}
		if (!takeoffAssistActive) {
			takeoffAssistActive = true;
			takeoffAssistCount++;
			String detail = bootstrap
					? String.format(java.util.Locale.ROOT,
							"bootstrap releases=%d rise=%.1f vy=%.2f->%.2f startY=%.1f peakY=%.1f",
							takeoffReleaseCount, takeoffPeakY - takeoffStartY,
							velocity.y, assistedVy, takeoffStartY, takeoffPeakY)
					: String.format(java.util.Locale.ROOT,
							"drop=%.1f vy=%.2f->%.2f startY=%.1f peakY=%.1f",
							takeoffPeakY - p.getY(), velocity.y, assistedVy, takeoffStartY, takeoffPeakY);
			box("[起飞辅助] " + detail + " @ " + fmtPos(p));
			System.out.println("[Oleda][flight] 起飞辅助启用: " + detail);
			FlightTelemetry.op("takeoff_assist", detail);
		}
		return true;
	}

	// ── 巡航 ───────────────────────────────────────────────────────────────

	private String ascentWait(LocalPlayer player, long now) {
		if (launchIgniteAt >= 0) return "ignite";
		if (!takeoffChargeGate.canBeginNext(now, player.tickCount)) return "restart";
		if (TakeoffChargeGate.awaitingMotion(takeoffReleaseAt, now, takeoffMotionVy,
				cruiseY - player.getY(), par.ascentStopMarginBlocks)) return "motion";
		return "coast_or_handoff";
	}

	private String probeStage() {
		if (phase == Phase.ASCEND) return "ascend";
		if (phase != Phase.CRUISE) return "exit";
		if (cruiseRecovery.active()) return "recovery";
		if (cruiseEntry.active()) return "entry";
		return "normal";
	}

	private void tickCruise(LocalPlayer p, long now) {
		// 重触发暂停期间不摆视觉假蓄力:暂停(≥2 个踢间隔)比视觉间隔(1500ms)长,
		// 不挡的话暂停中后段又摆上姿势,与 enterReArm 的清姿势注释自相矛盾。
		if (!reArm.paused(now) && TridentReleasePolicy.mayRestart(lastReleaseTick, p.tickCount, now - lastKickReleaseAt)) {
			tickTridentVisual(p, now);
			if (riptideMode) tickCruiseKick(p, now);
		} else if (riptideMode && !kicking) {
			probe.blocked = reArm.paused(now) ? "rearm" : "restart";
		}
		double distXz = horizDist(p, target);
		if (riptideMode) {
			Vec3 pk = p.getDeltaMovement();
			double hvm = Math.hypot(pk.x, pk.z) * 20.0;
			CruiseRecoveryBurst.End recoveryEnd = cruiseRecovery.observe(now, hvm);
			if (recoveryEnd != CruiseRecoveryBurst.End.NONE) {
				logCruiseRecoveryEnd(recoveryEnd, p, now);
			}
			CruiseEntryBurst.End entryEnd = cruiseEntry.observe(now, hvm);
			if (entryEnd != CruiseEntryBurst.End.NONE) {
				logCruiseEntryEnd(entryEnd, p, now);
			}
			tickCruiseDropDiagnostic(p, now, hvm, distXz);
			cruiseGate.noteTick(hvm);   // r8 出脚门的衰减参照(每拍)
			if (hvm > kickHvPeak) kickHvPeak = hvm;
			if (hvm > impulsePeak) impulsePeak = hvm;
			// 接替单段记账 + 上限(1.3.7):服务器持续拒绝结算(夜航实证单段 75-100s)期间,
			// 爬行不是我们的停滞——停滞看门狗在接替期整体豁免(见 tickStall),失控由这里兜底:
			// 单段超 relayMaxEpisodeMs 仍未恢复 → 判失败受控降落(绝不无限飘)。
			if (reArm.relaying()) {
				if (relayEpisodeStart == 0) {
					relayEpisodeStart = now;
					relayEpisodeStartDist = distXz;
				} else if (now - relayEpisodeStart > (long) par.relayMaxEpisodeMs) {
					phase = Phase.FAILED;
					message = "接替超时(" + Math.round(par.relayMaxEpisodeMs / 1000.0)
							+ "s 未恢复,服务器持续拒绝结算)";
					return;
				}
			} else {
				relayEpisodeStart = 0;
			}
			// 4Hz 脉冲曲线采样(1.3.4):速度调参的底图——弹射上升/间隙衰减的锯齿全貌。
			if (now - lastSpdAt >= 250) {
				lastSpdAt = now;
				FlightTelemetry.spd(hvm, p.getY(), distXz, kicking, reArm.relaying(), p.getX(), p.getZ());
				FlightTelemetry.pace(mc.getFps(), pace.sample()); // r9d
			}
			// ★ 踢饥饿看门狗(1.3.13 接替期;1.3.15 扩到全巡航):踢循环可能被残留状态死锁
			// (10-12 接替期 145s 零踢;10-13 非接替期 50s 零踢——使用态残留挡在起踢门前,
			// 巡航里起踢前的残留清理是死代码,旧看门狗只管接替期=这半边无监视)。踢是重启
			// 激流的唯一手段,饥饿=永远等不到恢复。>5s 无真实释放:
			//   · 必记现场遥测(using/kicking/spin/三叉戟/耐久%)——三叉戟不在手或耐久≤5%
			//     是合法停踢,靠字段区分;
			//   · using/kicking 残留 → 强制清理 + 节拍复位,踢循环下一拍自愈。
			long expectedReleaseGap = Math.max(5000L, (long) par.cruiseKickIntervalMs
					+ Math.max(currentHoldMs, (long) par.riptideHoldMs) + 2500L);
			if (lastKickReleaseAt > 0 && now - lastKickReleaseAt > expectedReleaseGap && !reArm.paused(now)) {
				ItemStack mh = p.getMainHandItem();
				boolean hasTrident = !mh.isEmpty() && mh.is(Items.TRIDENT);
				double durPct = (hasTrident && mh.getMaxDamage() > 0)
						? (double) (mh.getMaxDamage() - mh.getDamageValue()) / mh.getMaxDamage() : -1.0;
				FlightTelemetry.kickStarve(p.isUsingItem(), p.isAutoSpinAttack(), kicking,
						hasTrident, durPct, horizDist(p, target), now - lastKickReleaseAt, now);
				if (kicking || isTridentUse(p)) {
					forceCleanup(p);
					lastKickAt = now - (long) par.cruiseKickIntervalMs;
					dbg("[踢] 饥饿自愈(全巡航):using/kicking 残留已清,下一拍复踢");
				}
			}
			// ★ 速度塌陷检测(2026-10-10 首轮实机补丁;1.3.12 修盲区):纯激流远场硬跌
			// (服务器不认动量、把速度拍零)是 spin 旗与耐久Δ 都抓不到的失效形态;用速度本身判。
			// 1.3.12 修复:原判定带 `!kicking` 门——踢循环 600ms 蓄力/200ms 间隙,
			// 拍零后的低速重建期大部分落在蓄力里,观察采样凑不满 400ms 阈值 ⇒
			// 「拍零风暴」漏检(10-12 实测:每 5-7s 拍零一次、每次重建 4-5s,一段 60s 亏 17s)。
			// 现在蓄力期照常观察:拍零 → 400ms 判塌陷 → 接手保底一拍拉回 250(主人口径:中断
			// 后接手保持速度,重启完成即撤)。近目标由 NEAR_DIST 挡住,起飞斜坡由 ARM_MPS 挡。
			// r14（2026-12-15）：恢复档激活时不判「速度塌陷」——拉回是服务端把速度清零、恢复档
			// 正在重建，0.5 秒后的这次误触发会把 lastKickAt 重置、恢复第二脚晚 0.45 秒
			// （13:27/13:31 两趟实证：relay_on 71.80 / 54.70，出脚间隔 1.05/1.10 秒而不是 0.65）。
			if (!reArm.paused(now) && !cruiseRecovery.active() && par.collapseMps > 0
					&& collapse.observe(now, hvm, distXz, par.collapseMps, (long) par.collapseMs)) {
				enterReArm(p, now, "速度塌陷(已低于" + (int) par.collapseMps + "m/s 持续≥"
						+ (int) par.collapseMs + "ms,当前" + Math.round(hvm) + "m/s)");
			}
		}
		if (distXz <= par.approachRadius) {
			// 指定 y:进逼近前跑 OBFS 反向扫描,选「能走到目标」的最近可降落点
			// (bot findLandingSpot 的 knowY 分支;落差/可达模型见 LandingScan 类注释)。
			tryLandingScan(now);
			// 落点危险(岩浆/树叶/雪片顶)不直降,转应急平台扫描(bot findLandingSpot 安全判定)。
			// 有 OBFS 落点时目标柱本身不再强制安全(落点在别处)。
			if (landingSpot == null && landingUnsafe()) {
				phase = Phase.EMERGENCY;
				message = "落点危险(岩浆/火/仙人掌等),转应急平台";
				return;
			}
			phase = Phase.APPROACH;
			message = "进入逼近";
			return;
		}
		if (now - cruiseStart > CRUISE_TIMEOUT_MS) {
			phase = Phase.FAILED;
			message = "巡航超时";
			return;
		}
		guardTerrainAhead(p, now, distXz);
		// 进度看门狗(bot cruise_no_progress L2138-2145):2min 窗口内距目标缩短 <100 → 中止。
		// 覆盖停滞看门狗的盲区:高速绕圈/背飞时水平均速不低、dist 却不降。
		if (progressWindowStart == 0) {
			progressWindowStart = now;
			progressStartDist = distXz;
		} else if (now - progressWindowStart >= PROGRESS_WINDOW_MS) {
			double gained = progressStartDist - distXz;
			dbg("[进度看门狗] " + PROGRESS_WINDOW_MS / 1000 + "s 距目标缩短 " + String.format(java.util.Locale.ROOT, "%.1f", gained)
					+ " 格(起点距 " + String.format(java.util.Locale.ROOT, "%.1f", progressStartDist) + " 现距 " + String.format(java.util.Locale.ROOT, "%.1f", distXz) + ")");
			if (gained < PROGRESS_MIN_BLOCKS) {
				phase = Phase.FAILED;
				message = "巡航无进展(" + Math.round(gained) + " 格/2min)";
				return;
			}
			progressWindowStart = now;
			progressStartDist = distXz;
		}
		// 鞘翅意外关闭:物理证据去抖 → 显式重启 ≤3 次(bot L2075-2131)
		if (!p.isFallFlying()) {
			if (!watchElytraClosed(p, now)) return;
		} else {
			elytraClosedSince = 0;
		}
		// 激流使用真实冲量、条件补速与中断接替；近场按距离减速。
		// 烟花远距推进保留自然动量，末段直接减速；高度带单独修正 vy。
		// 1.3.18 视线人形抖动:每 250ms 换一次 ±kickLookJitterDeg 的朝向偏移(俯仰 1/3 幅度),
		// 破「每 tick 完美锁 yaw」的机器特征。1.5° 对前进方向的影响 cos≈0.9997,可忽略。
		if (par.kickLookJitterDeg > 0 && now - lastLookJitterAt >= LOOK_JITTER_MS) {
			lastLookJitterAt = now;
			lookJitterYaw = KickJitter.lookJitterDeg(par, kickRng);
			lookJitterPitch = KickJitter.lookJitterDeg(par, kickRng) * 0.34;
		}
		double dy = cruiseY - p.getY();
		Vec3 vel = p.getDeltaMovement();
		double hvNow = Math.hypot(vel.x, vel.z) * 20.0;
		double band = Math.max(5.0, par.cruiseBandBlocks);
		double cruisePitchDeg = cruiseControlPitchDeg(dy, band, hvNow, kicking,
				par.cruisePitchRad, par.kickReleasePitchDeg,
				par.cruiseDiveBelowMps, par.cruiseDivePitchDeg);
		if (riptideMode) {
			cruisePitchDeg = trimCruisePitch(dy, vel.y, band, hvNow, par.cruisePitchRad,
					par.cruiseDiveBelowMps, par.cruiseDivePitchDeg, cruisePitchDeg);
		}
		currentCruisePitchDeg = cruisePitchDeg;
		faceTowards(p, target.getX() + 0.5, target.getZ() + 0.5,
				Math.toRadians(cruisePitchDeg), lookJitterYaw, lookJitterPitch);
		// 预蓄跨过转段后，至少用一拍把朝向和俯仰交给巡航，最早下一拍松手。
		if (takeoffChargeGate.reservedForEntry()) takeoffChargeGate.reset();
		if (now < coastUntil && !reArm.relaying()) {
			// r17（2026-12-16）：纯三叉戟自然物理——coast 窗口不再写速度（原来每 tick 钳 vy 再 setDeltaMovement）。
			// 让服务端冲量和原版鞘翅物理自己走；接替期保底走下方水平控制分支（floor>0 时）。
			tickStall(p, now, distXz, riptideMode ? STALL_MPS_RIPTIDE : STALL_MPS_FIREWORK);
			return;
		}
		// r17（2026-12-16）：纯三叉戟自然物理——巡航不再每 tick 写速度（删掉了高度带加减 vel.y、
		// verticalCap 钳制与 setDeltaMovement）。高度只用视线俯仰交给原版鞘翅滑翔物理：
		// 带外抬头 20° 自然爬升、带外低头 12° 自然俯冲；带内保持巡航俯仰。近场减速与辅助分支不动。
		// Altitude correction wins even during a held charge: the server applies the
		// trident impulse from the latest received look, so the whole hold must carry
		// the altitude-control pitch rather than snapping back to a flat release angle.
		p.setXRot((float) cruisePitchDeg);
		double dx = target.getX() + 0.5 - p.getX();
		double dz = target.getZ() + 0.5 - p.getZ();
		double d = Math.max(0.01, Math.sqrt(dx * dx + dz * dz));
		if (riptideMode) {
			cruiseTicks++;
			speedCoverage.nextTick();
			// 水平控制只保留近场减速、接替期保底和非接替期的条件补速。
			// 正常巡航不会每 tick 设置固定速度；辅助补速仍是客户端速度写入。
			Vec3 cur = p.getDeltaMovement();
			double hv = Math.hypot(cur.x, cur.z);
			double desired = Math.max(0.2, distXz * par.cruiseDirectSlope);
			double floor = par.cruiseCoastFloor;
			// 补速只跟随有效且新鲜的实际冲量；目标上下界从当前参数读取。
			double assistTarget = par.cruiseAssistTarget;
			double assistQuote = 0;
			if (assistTarget > 0) {
				double q = LocalFlightManager.serverQuoteBlocks(now, QUOTE_STALE_MS);
				if (q > 0) {
					assistQuote = q;
					double t = q - par.cruiseAssistQuoteUnder;
					if (t < par.cruiseAssistQuoteMin) t = par.cruiseAssistQuoteMin;
					if (t > assistTarget) t = assistTarget;
					assistTarget = t;
				} else {
					assistTarget = 0;   // 报价不新鲜:等服务器开口,这一段交给自然动量
				}
			}
			// 低于动态目标减迟滞带才置位，补回目标后停止。
			double assistDrop = assistTarget - par.cruiseAssistGap;
			// ★ 闩锁式介入:速度跌破 assistDrop → 判定掉速并闩锁(起飞爬升时速度天然低,同样命中);
			// 补到 assistTarget 才解锁撒手。闩锁期间即使已回升到门限之上也继续补完这一整段。
			// ⚠ 过冲 + 超时:只按 target 补时,目标附近「add ≈ 衰减量」会永远差一点解不开闩锁,
			// 故允许多补 ASSIST_OVERSHOOT 助其真正越过目标,并用 ASSIST_MAX_MS 超时兜底防卡死。
			if (assistTarget > 0 && !reArm.relaying()) {
				if (hv < assistDrop) {
					if (!assistLatched) {
						assistLatched = true;
						assistLatchedAt = now;
					}
				} else if (hv >= assistTarget || now - assistLatchedAt > ASSIST_MAX_MS) {
					assistLatched = false;
				}
			} else {
				assistLatched = false;
			}
			if (hv > desired) {
				p.setDeltaMovement(dx / d * desired, cur.y, dz / d * desired);
			} else if (reArm.relaying() && floor > 0 && hv < floor && desired > floor
					&& speedCoverage.tryAcquire()) {
				// 中断重建时按当前参数保底；和动态补速共用本趟覆盖预算。
				liftSinceLastRelease = true;
				relayTicks++;   // 接替保底也算写入(主人授权的唯一保底),单独计数
				if (hv > 0.3) {
					p.setDeltaMovement(cur.x / hv * floor, cur.y, cur.z / hv * floor);
					FlightTelemetry.relayLift(hv * 20, floor, false, now);
				} else {
					// 近停(硬停后速度≈0):原方向不可靠,直接朝目标以保底速抬。
					p.setDeltaMovement(dx / d * floor, cur.y, dz / d * floor);
					FlightTelemetry.relayLift(hv * 20, floor, true, now);
				}
			} else if (assistLatched && !reArm.relaying() && desired > assistTarget
					&& hv < assistTarget && speedCoverage.tryAcquire()) {
				// 条件满足后消费一个覆盖tick，仅在已累积额度内增加速度。
				double rate = par.cruiseAssistRate > 0 ? par.cruiseAssistRate : assistTarget;
				// 多补一点过冲量,助其真正越过目标(否则在目标下方与衰减拉锯,见闩锁处注释)
				double add = Math.min(rate, assistTarget + ASSIST_OVERSHOOT - hv);
				double newHv = hv + add;
				assistTicks++;   // 覆盖率分子:真正写了速度的拍
				if (hv > 0.3) {
					p.setDeltaMovement(cur.x / hv * newHv, cur.y, cur.z / hv * newHv);
				} else {
					// 近停:原方向不可靠,直接朝目标抬
					p.setDeltaMovement(dx / d * newHv, cur.y, dz / d * newHv);
				}
				FlightTelemetry.assistLift(hv * 20, add * 20, distXz, hv <= 0.3, now,
						assistQuote * 20, assistTarget * 20);
			}

		} else if (distXz > par.slowdownDist) {
			// 烟花远距段:周期点发推进,不覆盖水平动量
			tickFirework(p, now);
		} else {
			// 烟花末段减速:每 tick 直接设水平速度=朝目标×(按距离平滑递减),防冲头
			double speed = Math.min(par.approachSpeed, distXz * par.approachSlopePerBlock);
			p.setDeltaMovement(dx / d * speed, p.getDeltaMovement().y, dz / d * speed);
		}
		tickStall(p, now, distXz, riptideMode ? STALL_MPS_RIPTIDE : STALL_MPS_FIREWORK);
	}

	/** 鞘翅意外关闭守护:物理证据(漂移)确认真失速才重启。返回 true=已恢复可继续巡航。 */
	private boolean watchElytraClosed(LocalPlayer p, long now) {
		long since = elytraClosedSince;
		if (since == 0) {
			elytraClosedSince = now;
			return true;
		}
		// 立即显式重启(限流:200ms 内不重复发),最多 3 次(bot 显式重启 ≤3 次)
		if (now - lastReopenAt > 200 && reopenCount < 3) {
			p.startFallFlying();
			p.connection.send(new ServerboundPlayerCommandPacket(p,
					ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
			lastReopenAt = now;
			reopenCount++;
			FlightTelemetry.reopen(p.fallDistance, phase.name(), p.getY(), reopenCount);
			box("[巡航] 滑翔被取消 → 第 " + reopenCount + " 次重展 @ " + fmtPos(p));
		}
		// 2s 内没恢复 → 判失败(受控缓降由 safeStop 兜底)
		if (now - since > 2000) {
			phase = Phase.FAILED;
			message = "鞘翅意外关闭且重启无效";
			return false;
		}
		return true;
	}

	private long elytraClosedSince;
	private long lastReopenAt;
	private int reopenCount;
	/** 进度看门狗:窗口起点距目标的水平距离(bot 用"距离缩短量"而非位移,天然覆盖绕圈)。 */
	private double progressStartDist = -1;
	private long progressWindowStart;
	/** 遥测节流。 */
	private long lastTelemetryAt;
	/** 服务器校正观测:上一 tick 位置 / 上次 pos_jump 记录时刻(1.3.2)。 */
	private Vec3 lastTickPos;
	private long lastPosJumpAt;
	/** r9d:客户端节拍遥测(只记录,不改行为)。 */
	private final TickPace pace = new TickPace();

	// ── 精细逼近 ───────────────────────────────────────────────────────────

	/**
	 * 指定 y 的 OBFS 落点扫描（最多 3 次、每次间隔 1s）。区块补载慢时（刚进服/远视距不足）
	 * 首次扫描可能全空手——bot 对未加载/noSolid 比例高有 1s 重扫，这里对齐（评审 2026-09-21）。
	 */
	private void tryLandingScan(long now) {
		if (specifiedY == NO_Y || landingSpot != null) return;
		if (landingScanAttempts >= 3 || now < nextLandingScanAt) return;
		landingScanAttempts++;
		nextLandingScanAt = now + 1000L;
		LandingScan.Result r = LandingScan.find(mc.level, target.getX(), specifiedY, target.getZ());
		if (r != null) {
			landingSpot = r.spot();
			message = "选定落点";
			dbg("[降落] OBFS 落点 (" + landingSpot.getX() + "," + landingSpot.getY() + ","
					+ landingSpot.getZ() + ") 半径 " + r.radius() + " 可达格 " + r.reachCells()
					+ " 目标=(" + target.getX() + "," + specifiedY + "," + target.getZ() + ")");
			box("[降落] OBFS 落点 (" + landingSpot.getX() + "," + landingSpot.getY() + ","
					+ landingSpot.getZ() + ") 半径 " + r.radius() + " 可达格 " + r.reachCells());
		} else {
			dbg("[降落] OBFS 第 " + landingScanAttempts + "/3 次未找到可达落点"
					+ (landingScanAttempts >= 3 ? "(放弃,回退目标柱顶面直降+步行)" : "(1s 后重试,等区块补载)"));
			if (landingScanAttempts >= 3) {
				box("[降落] OBFS 3 次未找到落点,回退目标柱顶面");
			}
		}
	}

	/**
	 * 精细逼近。落点在下方时走「走廊式」:先在当前(巡航)高度水平飞到落点正上方,
	 * 再交给 {@link #tickDescend} 垂直下降;只有落点不低于双脚时才沿用旧 3D 斜线逼近。
	 *
	 * <p><b>为什么不能再斜线俯冲(2026-09-23 摔死根治②)</b>:落点列在 OBFS 扫描时验证过
	 * 「头顶到 320 全开」——垂直下降必然无遮挡;而旧版从 40 格外就朝落点做 3D 斜线俯冲,
	 * 斜线走廊穿过的是**未验证**的邻列。09-23 两次死亡现场:落点 (5929,130,27932) 旁 3 格的
	 * 机器顶面 (·,191,27929) 把斜线拦腰截断——俯冲(=2 格/拍)累积的 fallDistance 触顶结算,
	 * 满血直接死(死亡报道「从高处自由落体」)。水平段钳 fineMaxSpeed、垂直段才吃
	 * DESCEND 的快档(13 格/拍),总耗时比旧斜线(全程被 fineMaxSpeed 压着)只快不慢。
	 */
	private void tickApproach(LocalPlayer p) {
		tryLandingScan(System.currentTimeMillis()); // 逼近途中继续补扫(区块随飞近补载)
		// 有 OBFS 落点时逼近它(落点可能在目标旁 25/50/100 内);否则朝目标(2D 同理).
		BlockPos ap = landingSpot != null ? landingSpot : target;
		Vec3 t = new Vec3(ap.getX() + 0.5, ap.getY() + 0.5, ap.getZ() + 0.5);
		Vec3 pos = p.position();
		double distXz = Math.hypot(ap.getX() + 0.5 - pos.x, ap.getZ() + 0.5 - pos.z);
		// 走廊模式:落点明显低于双脚(≥3 格)。收得更紧的到达半径(1.5)保证垂直下降
		// 开始时水平偏移极小,减少下降途中横掠未验证格的时间。
		boolean corridor = pos.y > ap.getY() + 3;
		double arriveR = corridor ? Math.min(par.arriveRadius, 1.5) : par.arriveRadius;
		if (distXz <= arriveR) {
			// 进到达半径:强制水平刹停防惯性绕圈(bot L1800-1804)
			Vec3 cur = p.getDeltaMovement();
			p.setDeltaMovement(0, cur.y, 0);
			phase = Phase.DESCEND;
			message = "下降";
			landingDescent.reset();   // 新一趟下降:自适应档位从「参数原值」重来
			box("[降落] 进入下降 离落点顶 " + String.format(java.util.Locale.ROOT, "%.0f", pos.y - ap.getY())
					+ " 格 滑翔=" + p.isFallFlying());
			return;
		}
		if (corridor) {
			// 平飞对正落点正上方:水平钳速同精细逼近(下限 0.25 保证收敛),
			// 垂直维持巡航高度带(复用巡航的托底/下压速率与垂直护栏)。
			double speed = Math.min(par.fineMaxSpeed, Math.max(0.25, distXz * par.fineGain));
			double nx = distXz > 1e-4 ? (ap.getX() + 0.5 - pos.x) / distXz : 0;
			double nz = distXz > 1e-4 ? (ap.getZ() + 0.5 - pos.z) / distXz : 0;
			double dyC = cruiseY - pos.y;
			double vy = p.getDeltaMovement().y;
			if (dyC > 5) {
				vy += par.ascendUpRateSlow;
			} else if (dyC < -5) {
				vy -= par.upRateRiptide;
			}
			vy = Math.max(-par.verticalCap, Math.min(par.verticalCap, vy));
			faceTowards(p, ap.getX() + 0.5, ap.getZ() + 0.5, par.cruisePitchRad);
			p.setDeltaMovement(nx * speed, vy, nz * speed);
			return;
		}
		// 精细逼近:钳速 = min(0.9, dist*0.12)/tick(bot FINE_APPROACH)
		double speed = Math.min(par.fineMaxSpeed, pos.distanceTo(t) * par.fineGain);
		Vec3 dir = t.subtract(pos).normalize();
		faceTowards(p, t.x, t.z, Math.asin(Math.max(-1, Math.min(1, dir.y))) * -1);
		p.setDeltaMovement(dir.scale(speed));
	}

	// ── 降落(bot descendToLanding L2157-2253) ─────────────────────────────

	private void tickDescend(LocalPlayer p) {
		Vec3 pos = p.position();
		// 有 OBFS 落点:降到落点(feet);否则维持既有行为(目标柱顶面)。
		int landX = landingSpot != null ? landingSpot.getX() : target.getX();
		int landY = landingSpot != null ? landingSpot.getY() : resolveLandingY();
		int landZ = landingSpot != null ? landingSpot.getZ() : target.getZ();
		double targetY = landY;
		double horiz = Math.hypot(landX + 0.5 - pos.x, landZ + 0.5 - pos.z);
		// 到达:水平 ≤1.0 且贴地(或水面 +1.5 格内)。水平从 1.5 收紧到 1.0(2026-09-23):
		// 落点差 1~1.5 格时该走「步行段」走到真正的精确目标,而不是当场宣布到达。
		if (horiz <= 1.0 && p.onGround()) {
			box("[落地] onGround 水平=" + String.format(java.util.Locale.ROOT, "%.2f", horiz)
					+ " fallDistance=" + String.format(java.util.Locale.ROOT, "%.1f", p.fallDistance)
					+ " 滑翔=" + p.isFallFlying() + " @ " + fmtPos(p));
			if (specifiedY != NO_Y && !nearExactTarget(p)) {
				// 指定 y:落点(OBFS 选点或柱顶回退)不是终点,走到精确目标才算(男中音,无限落差)
				phase = Phase.WALK_TO_TARGET;
				message = landingSpot != null ? "降落完成,步行至目标" : "柱顶降落,步行至目标";
				return;
			}
			box("[到达] 水平=" + String.format(java.util.Locale.ROOT, "%.2f", horiz)
					+ " 垂直差=" + String.format(java.util.Locale.ROOT, "%.1f", p.getY() - arrivalReferenceY())
					+ " @ " + fmtPos(p));
			phase = Phase.ARRIVED;
			message = "已到达目标";
			return;
		}
		if (horiz <= 1.5 && pos.y <= targetY + 1.5 && (p.isInWater() || surfaceIsWaterLike(landX, (int) targetY - 1, landZ))) {
			phase = Phase.ARRIVED;
			message = "已到达目标(水面)";
			return;
		}
		// 已落地但滑不到落点(被墙/落差挡住):2s 后不再死等 —— 指定 y 转步行段走完最后几格,
		// 2D 按当前落点如实报到达(带偏移量),绝不让 DESCEND 无限空转。
		if (p.onGround()) {
			if (descendGroundSince == 0) {
				descendGroundSince = System.currentTimeMillis();
			} else if (System.currentTimeMillis() - descendGroundSince > 2000) {
				if (specifiedY != NO_Y) {
					phase = Phase.WALK_TO_TARGET;
					message = "降落偏移,步行至目标";
					box("[降落] 落地偏移 " + String.format(java.util.Locale.ROOT, "%.1f", horiz) + " 格,转步行段");
				} else {
					phase = Phase.ARRIVED;
					message = "已到达目标(落点偏移 " + Math.round(horiz) + " 格)";
				}
				return;
			}
		} else {
			descendGroundSince = 0;
		}
        landingDescent.tick(mc, p, new BlockPos(landX, landY, landZ), par);
	}

	/**
	 * 最终降落面的 y：有 OBFS 落点用落点，否则走柱顶解析（{@code resolveLandingY}）。
	 * 给进度/遥测算「真实剩余路程」用 —— 2026-09-24 用户抓出：进度只算 xz,
	 * 落差 61 格在进度上**完全不可见**（到达判定同病）。
	 * 还没进降落阶段（无落点、未解析）返回 {@link Integer#MIN_VALUE}。
	 */
	public int landingSurfaceY() {
		if (landingSpot != null) return landingSpot.getY();
		if (phase == Phase.DESCEND || phase == Phase.WALK_TO_TARGET
				|| phase == Phase.ARRIVED || specifiedY != NO_Y) {
			return resolveLandingY();
		}
		return Integer.MIN_VALUE;
	}

	/** 本趟巡航峰值水平速度（m/s）——HUD/小结用：判断下发档有没有真正跑满
	 *  （使用实际行进距离和已耗时间估算，不依赖固定的巡航速度上限）。 */
	public double peakMps() {
		return peakMps;
	}

	/** 当前选定的 OBFS 落点（未选定 = null）。给进度条/预计时间的「航路点」用：
	 *  剩余路程 = 到落点的距离 + 落点→目标的步行段（见 LocalFlightManager.updateFlightTelemetry）。 */
	public BlockPos landingSpot() {
		return landingSpot;
	}

	/** 相位起点时刻(飞行中 ETA 算「这一段已经进行了多久」)。 */
	long phaseStartedAt() {
		return phaseStartedAt;
	}

	boolean riptideMode() {
		return riptideMode;
	}

	/** 本趟巡航段已推进的水平距离(格);没进过巡航给 -1。 */
	double cruiseCoveredM(double remainingNow) {
		return cruiseEnterRemaining >= 0 ? Math.max(0, cruiseEnterRemaining - remainingNow) : -1;
	}

	/** 本趟巡航段已进行的时间(秒);不在巡航给 -1。 */
	double cruiseElapsedS(long now) {
		return phase == Phase.CRUISE ? (now - phaseStartedAt) / 1000.0 : -1;
	}

    private double groundGapBelow(LocalPlayer p) {
        return LandingDescent.groundGapBelow(mc, p);
    }

	/** 玩家是否已在精确目标附近(水平 ≤1 且 |y-到达基准 y| ≤2)。水平从 2 收紧到 1(2026-09-23):
	 *  掉在 2 格外就报到达 = 用户反馈的「似乎并不会最终真的到达 y」;现在 >1 格一律交给步行段走完。
	 *  垂直基准见 {@link #arrivalReferenceY}(2026-10-10:登记 y 不可达时回退可达面,否则永不可能满足)。 */
	private boolean nearExactTarget(LocalPlayer p) {
		double dx = target.getX() + 0.5 - p.getX();
		double dz = target.getZ() + 0.5 - p.getZ();
		if (Math.hypot(dx, dz) > 1.0) return false;
		return specifiedY == NO_Y || Math.abs(p.getY() - arrivalReferenceY()) <= 2.0;
	}

	/** 指定 Y 必须到达该高度;仅无 Y 订单使用降落面,不可达目标由有限重试熔断。 */
	private double arrivalReferenceY() {
		if (specifiedY != NO_Y) return WalkTargetMath.referenceY(specifiedY, target.getY());
		int surface = landingSpot != null ? landingSpot.getY() : resolveLandingY();
		return WalkTargetMath.referenceY(null, surface);
	}

	/** 步行段实际寻路终点:到达基准回退到可达面时,Baritone 目标也一起改到该面
	 *  (否则它朝地下寻路,永远走不到;正常点位与本值等价于原目标)。 */
	private BlockPos walkGoal() {
		double ref = arrivalReferenceY();
		if (ref == specifiedY) {
			return target;
		}
		return new BlockPos(target.getX(), (int) Math.floor(ref), target.getZ());
	}

	static boolean isWalkNearbyArrival(double horiz, double dyAbs) {
		return horiz <= 8.0 && dyAbs <= 3.0;
	}

	/**
	 * 落地后的步行段(指定 y 专用):Baritone 无限落差(复现 bot pathfinder 的
	 * maxDropDown=Infinity)走到精确目标;步行途中盯下落自动展开鞘翅受控缓降
	 * (无限落差允许从高处下去,但玩家不能自由落体——摔伤/丢装备是红线)。
	 */
	private void tickWalkToTarget(LocalPlayer p, long now) {
		if (!walkStarted) {
			walkStarted = true;
			walkStartAt = now;
			walkStartDist = WalkProgress.start(walkDistance(p, walkGoal()));
			walkRetryGate.reset();
			BaritoneLocal.setUnlimitedFall(true);
			walkGoalRadius = 1;   // 先按"站到目标格/紧邻"找
			BlockPos goal = walkGoal();
			walkRetryGate.start();
			walkProgressWatchdog.reset();
			dbg("[步行] 等待 Baritone 世界与区块就绪 目标(" + goal.getX() + "," + goal.getY() + ","
					+ goal.getZ() + ")");
			box("[步行] 等待寻路环境就绪 落点→目标(" + target.getX() + "," + target.getY() + ","
					+ target.getZ() + ") Baritone目标(" + goal.getX() + "," + goal.getY() + "," + goal.getZ() + ")"
					+ " 当前位置 " + fmtPos(p));
		}
		// 受控缓降看门狗:下落中自动展翼(限流 200ms),滑翔中朝目标缓降;落地收翼交还 Baritone
		if (!p.onGround()) {
			if (!p.isFallFlying() && p.getDeltaMovement().y < -0.6 && p.fallDistance > 3) {
				if (now - lastGlideAt > 200) {
					lastGlideAt = now;
					p.startFallFlying();
					p.connection.send(new ServerboundPlayerCommandPacket(p,
							ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
					dbg("[步行] 检测到大落差下落,自动展开鞘翅受控缓降");
				}
			} else if (p.isFallFlying()) {
				double dx = target.getX() + 0.5 - p.getX();
				double dz = target.getZ() + 0.5 - p.getZ();
				double d = Math.sqrt(dx * dx + dz * dz);
				// ⚠ 2026-10-18: -10 是度(滑翔缓降时略微抬头), 原来被当弧度放大成 -90°。
				faceTowardsDeg(p, target.getX() + 0.5, target.getZ() + 0.5, -10);
				// Keep the same smooth horizontal correction as normal descent, with a wider
				// cap so this safety glide can still make progress toward the walk goal.
				double speed = Math.min(3.0, d * 0.12);
				double gap = groundGapBelow(p);
				double cap = safeDescentSpeed(3.5, gap, gap,
						par.descendSlowSpeed, par.descendMidThreshold, true);
				double nx = d > 0.05 ? dx / d : 0.0;
				double nz = d > 0.05 ? dz / d : 0.0;
				p.setDeltaMovement(nx * speed, -cap, nz * speed);
			}
		} else if (p.isFallFlying()) {
			p.stopFallFlying();
		}
		double dx = target.getX() + 0.5 - p.getX();
		double dz = target.getZ() + 0.5 - p.getZ();
		double horiz = Math.hypot(dx, dz);
		// **垂直必须到位**(用户口径 2026-09-24「你的验收标准是 xz 到位??」):
		// 指定 y → |y-到达基准y|(基准见 arrivalReferenceY:登记 y 不可达时回退目标柱可达面);
		// 无指定 y → 以降落面(OBFS 落点/柱顶)为基准,不再拿 0 蒙混 ——
		// 「水平 0 格、垂直差 61 格」也报到达,就是这里放过去的。
		double dyAbs = Math.abs(p.getY() - arrivalReferenceY());
		if (horiz <= 1.0 && dyAbs <= 2.0) {
			box("[到达] 步行 水平=" + String.format(java.util.Locale.ROOT, "%.2f", horiz)
					+ " 垂直差=" + String.format(java.util.Locale.ROOT, "%.1f", dyAbs)
					+ " @ " + fmtPos(p));
			phase = Phase.ARRIVED;
			message = "已到达目标(步行)";
			return;
		}
		// 判定口径对齐 bot:完成按「水平 ≤ reachRadius+5」(垂直只作为信息展示,不设硬门——
		// 登记 y 可能取机器顶面等不可站立高度,苛求垂直会误杀本来就在点上的情形)。
		if (now - walkStartAt > WALK_TIMEOUT_MS) {
			// Keep the existing nearby-success fallback: a route can stop a few blocks
			// short after the timeout, but only when both XZ and Y are already close.
			if (WalkArrivalPolicy.shouldFinishNormally(isWalkNearbyArrival(horiz, dyAbs),
					specifiedY != NO_Y, false, true, horiz)) {
				phase = Phase.ARRIVED;
				message = "已到达目标";
			} else {
				phase = Phase.FAILED;
				message = "无法步行至目标点(超时,水平 " + Math.round(horiz) + " 格,垂直差 "
						+ Math.round(dyAbs) + " 格)";
			}
			return;
		}
		// Retry both an idle failed route and an active route that has stopped making progress.
		BlockPos goal = walkGoal();
		double remaining = walkDistance(p, goal);
		boolean pathActive = BaritoneLocal.isPathing();
		if (pathActive) walkProgressWatchdog.record(remaining, now);
		boolean stalled = pathActive && walkProgressWatchdog.stalled(now);
		if (pathActive && !stalled) return;
		if (stalled) {
			try {
				BaritoneLocal.cancel();
			} catch (Throwable ignored) {
			}
			System.out.println("[Oleda][flight] [步行] 路径持续活动但无进展,取消并重试 @ " + fmtPos(p));
		}
		boolean environmentReady = BaritoneLocal.isWorldReadyForPath(mc, p.blockPosition());
		switch (walkRetryGate.next(pathActive && !stalled, environmentReady)) {
			case INITIAL -> {
				walkGoalRadius = 1;
				goal = walkGoal();
				walkProgressWatchdog.start(walkDistance(p, goal), now);
				BaritoneLocal.pathToNear(goal, walkGoalRadius);
				box("[步行] 环境就绪,开始 落点→目标(" + goal.getX() + "," + goal.getY() + "," + goal.getZ()
						+ ") 水平=" + String.format(java.util.Locale.ROOT, "%.1f", horiz)
						+ " 垂直差=" + String.format(java.util.Locale.ROOT, "%.1f", dyAbs) + " @ " + fmtPos(p));
			}
			case RETRY -> {
				walkGoalRadius = 2;
				goal = walkGoal();
				walkProgressWatchdog.start(walkDistance(p, goal), now);
				BaritoneLocal.pathToNear(goal, walkGoalRadius);
				box("[步行] 环境就绪且 Baritone 空闲未到位,重发寻路(第 " + walkRetryGate.retries() + "/"
						+ WALK_REPATH_MAX + " 次) 目标(" + goal.getX() + "," + goal.getY() + ","
						+ goal.getZ() + ") 水平=" + String.format(java.util.Locale.ROOT, "%.1f", horiz)
						+ " 垂直差=" + String.format(java.util.Locale.ROOT, "%.1f", dyAbs) + " @ " + fmtPos(p));
			}
			case WAIT -> { }
			case ACTIVE -> { }
			case EXHAUSTED -> {
				if (WalkArrivalPolicy.shouldFinishNormally(isWalkNearbyArrival(horiz, dyAbs),
						specifiedY != NO_Y, true, false, horiz)) {
					phase = Phase.ARRIVED;
					message = "已到达目标";
				} else {
					phase = Phase.FAILED;
					message = "无法步行至目标点(路径不可达,水平 " + Math.round(horiz)
							+ " 格,垂直差 " + Math.round(dyAbs) + " 格)";
				}
				box("[步行] 连续 " + WALK_REPATH_MAX + " 次寻路无结果,熔断 @ " + fmtPos(p));
			}
		}
	}

	private static double walkDistance(LocalPlayer player, BlockPos goal) {
		return Math.sqrt(player.distanceToSqr(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5));
	}

	/**
	 * 落地后步行段(寻路收尾)的进度 0..1(2026-12-20 主人:「另外给降落后的寻路收尾也加入这个进度显示」):
	 * 离目标还剩多少 / 步行开始时有多远。不在步行段给 -1。Loading 盒背景进度条用,见 LocalFlightManager.loadingBoxProgress。
	 */
	public double walkToTargetProgress() {
		LocalPlayer p = mc == null ? null : mc.player;
		if (phase != Phase.WALK_TO_TARGET || !walkStarted || p == null) return -1;
		return WalkProgress.fraction(walkDistance(p, walkGoal()), walkStartDist);
	}

	/** 退出步行段统一收尾:取消寻路 + 还原落差设置。 */
	private void endWalk() {
		walkStarted = false;
		walkStartDist = 0;
		walkProgressWatchdog.reset();
		try {
			BaritoneLocal.cancel();
		} finally {
			BaritoneLocal.setUnlimitedFall(false);
		}
	}

	// ── 落点安全(bot findLandingSpot 安全判定 L3491-3549) ──────────────────

	/** 目标列顶面 Y(bot resolveDirectLandingSurface;危险顶面返回 -1 交由应急平台兜底)。 */
	public int resolveLandingY() {
		if (mc.level == null) return target.getY() + 1;
		int minY = mc.level.getMinY();
		for (int y = mc.level.getMaxY(); y >= minY; y--) {
			BlockState st = mc.level.getBlockState(new BlockPos(target.getX(), y, target.getZ()));
			if (st.isAir()) continue;
			return y + 1;
		}
		return target.getY() + 1;
	}

	/** 顶面危险方块判定(〇.9.16 收紧:只拦真正会伤身/困死的顶面——岩浆/岩浆块/火/
	 *  营火/仙人掌/浆果丛/细雪)。
	 *  2026-09-21 双侧核对整改:原来按「方块名包含 火/岩浆/…」判定,在中文客户端
	 *  「火把」「灵魂火把」也命中"火"(顶面放火把的目标柱被误判成危险→劫持成应急降落),
	 *  而英文客户端"fire_coral"之类误伤、"campfire"又恰好命中——改成方块身份判定,
	 *  语言无关且精确。 */
	public boolean landingUnsafe() {
		if (mc.level == null) return false;
		int y = resolveLandingY() - 1;
		BlockState st = mc.level.getBlockState(new BlockPos(target.getX(), y, target.getZ()));
		return dangerousLandingSurface(st);
	}

	/** 危险顶面(身份判定;与 LandingScan.dangerous 同一集合口径)。 */
	static boolean dangerousLandingSurface(BlockState st) {
		return st.is(net.minecraft.world.level.block.Blocks.LAVA)
				|| st.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK)
				|| st.is(net.minecraft.world.level.block.Blocks.FIRE)
				|| st.is(net.minecraft.world.level.block.Blocks.SOUL_FIRE)
				|| st.is(net.minecraft.world.level.block.Blocks.CAMPFIRE)
				|| st.is(net.minecraft.world.level.block.Blocks.SOUL_CAMPFIRE)
				|| st.is(net.minecraft.world.level.block.Blocks.CACTUS)
				|| st.is(net.minecraft.world.level.block.Blocks.SWEET_BERRY_BUSH)
				|| st.is(net.minecraft.world.level.block.Blocks.POWDER_SNOW);
	}

	/**
	 * 表面是否水类(水面降落判定用)。<b>全部走方块身份判定</b>(2026-09-24 盘点抓出):
	 * 原来按**本地化名**判 `contains("lava")` —— 中文客户端「岩浆」不含 "lava",
	 * 岩浆会被当成水,抵达判定会宣布「已到达目标(水面)」(与 09-21 危险顶面整改同一类坑)。
	 * 水草类也一并从名字判定改身份判定(名字判定漏语种、随语言漂移)。
	 */
	private boolean surfaceIsWaterLike(int x, int y, int z) {
		if (mc.level == null) return false;
		BlockState st = mc.level.getBlockState(new BlockPos(x, y, z));
		if (st.is(net.minecraft.world.level.block.Blocks.LAVA)) return false;
		if (st.liquid()) return true;
		return st.is(net.minecraft.world.level.block.Blocks.SEAGRASS)
				|| st.is(net.minecraft.world.level.block.Blocks.TALL_SEAGRASS)
				|| st.is(net.minecraft.world.level.block.Blocks.KELP)
				|| st.is(net.minecraft.world.level.block.Blocks.KELP_PLANT);
	}

	// ── 推进机制:激流蓄力-释放(bot riptideKickOnce 语义;起飞弹射 + 巡航全天气真踢) ──
	// 〇.9.13 修复了缺失的 RELEASE_USE_ITEM 包(服务端在收到释放且蓄力 ≥10 tick 才结算)。
	// 巡航真踢:全天气(定制服自定义包实现,起飞踢已实证),0.8s 极限循环;释放后 0.25s coast
	// (直驱让行动量,否则弹射增量被下一 tick 覆盖=〇.9.5 慢根因)。

	/** 开始一次蓄力:防重激活(bot L513-517:usingHeldItem 残留先 release,否则服务端无视新 use)。 */
	private void startKick(LocalPlayer p, long now) {
		RiptideFireworkController.handoffToAutomaticFlight(mc);
		// 真踢接管 using 态:先清掉巡航视觉蓄力(纯清除,零物品回调,不发包),免两者抢 using
		if (fakeVisualActive) {
			fakeVisualActive = false;
			fakeVisualEnd = now;
			clearVisualUsing(p);
		}
		// Automatic flight owns the use transition. Offhand food, a stale
		// unrelated use, and a player-started main-hand charge all arrive here;
		// only a real main-hand trident charge may be adopted. Everything else
		// is released through gameMode (network packet), then we wait at least
		// one tick before starting our own trident use.
		boolean tridentUse = isTridentUse(p);
		if (!tridentUse && phase == Phase.ASCEND && !takeoffServerUseCleared) {
			takeoffServerUseCleared = true;
			if (mc.gameMode != null) {
				mc.gameMode.releaseUsingItem(p);
			} else {
				p.stopUsingItem();
			}
			takeoffUseHandoff.noteExplicitRelease(now);
			useOwner = this;
			handoffUseBarrier = true;
			System.out.println("[Oleda][flight] 起飞前清理残留使用态: 已发送 RELEASE_USE_ITEM"
					+ " using=" + p.isUsingItem() + " hand=" + p.getUsedItemHand()
					+ " main=" + p.getMainHandItem().getItem());
			return;
		}
		TakeoffUseHandoff.ObservedUse observed = !p.isUsingItem()
				? TakeoffUseHandoff.ObservedUse.NONE
				: (tridentUse ? TakeoffUseHandoff.ObservedUse.MAINHAND_TRIDENT
				: TakeoffUseHandoff.ObservedUse.OTHER);
		TakeoffUseHandoff.Decision handoff = takeoffUseHandoff.decide(observed, now);
		if (TakeoffUseHandoff.keepsVanillaUseBlocked(handoff)) {
			// Keep vanilla's startUseItem from re-consuming the remaining offhand
			// food while the release packet and the local using state settle.
			useOwner = this;
			handoffUseBarrier = true;
		}
		if (handoff == TakeoffUseHandoff.Decision.RELEASE_AND_WAIT) {
			boolean offhandFood = p.getUsedItemHand() == InteractionHand.OFF_HAND
					&& p.getUseItem().has(net.minecraft.core.component.DataComponents.FOOD);
			dbg("[起飞] " + (offhandFood ? "using_offhand_food" : "using_other_item")
					+ " → release_use_item,等待 using 清空后再启动主手三叉戟(第 "
					+ takeoffUseHandoff.releases() + " 次)");
			System.out.println("[Oleda][flight] 起飞使用态交接: "
					+ (offhandFood ? "副手食物" : "其它物品")
					+ " → RELEASE_USE_ITEM，等待本地 using 清空");
			if (mc.gameMode != null) {
				mc.gameMode.releaseUsingItem(p);
			} else {
				p.stopUsingItem();
			}
			return;
		}
		if (handoff == TakeoffUseHandoff.Decision.WAIT_FOR_CLEAR) {
			dbg("[起飞] waiting_use_clear using=" + p.isUsingItem()
					+ " hand=" + p.getUsedItemHand());
			return;
		}
		if (handoff == TakeoffUseHandoff.Decision.ADOPT_MAINHAND_TRIDENT) {
			if (riptideMode && phase == Phase.ASCEND) {
				holdKickUseKey();
				markKickStarted(p, now);
				dbg("[起飞] adopt_mainhand_trident,等待完整持握门后释放");
				return;
			}
			// A residual trident use outside ASCEND is not ours. Release it with
			// the network-aware path, then let the next kick retry after a beat.
			FlightTelemetry.markRelease("startKick-residual");   // 1.3.18 诊断
			try {
				if (mc.gameMode != null) mc.gameMode.releaseUsingItem(p);
			} finally {
				releaseKickUseKey();
			}
			// 服务器视角需要一拍确认,延后到下一 tick 再踢
			lastKickAt = now - (long) par.riptideGapMs + 100;
			dbg("[踢] 检测到残留使用中,已补发 RELEASE,推迟 100ms 再踢");
			return;
		}
		handoffUseBarrier = false;
		if (useOwner == this && !kickUseKeyHeld) useOwner = null;
		// ── 上一发结算采样（耐久变化只用于恢复证据与遥测）:距上一发释放已 ≥1 个踢间隔(≫RTT),
		// 此刻读主手耐久差就是那一发的真实结算结果:Δ≥1=结算(存活证据),Δ=0=确认未结算。
		// 只在主手仍是同一把可损三叉戟时采信(换手/不可损=判不了,不喂状态机也不报误判)。
		if (riptideMode && kickStartDamage >= 0) {
			ItemStack mh = p.getMainHandItem();
			if (!mh.isEmpty() && mh.is(Items.TRIDENT) && mh.getMaxDamage() > 0) {
				int delta = mh.getDamageValue() - kickStartDamage;
				int wasAttempt = reArm.attempt();
				boolean settled = reArm.noteSettleDelta(delta, now);
				if (settled && wasAttempt > 0) {
					relayOffTelemetry("durability", wasAttempt, p, now);
				}
				dbg("[踢] 上一发结算=" + (settled ? "是" : "否") + "(耐久Δ=" + delta
						+ " 连续未结算=" + reArm.consecUnsettled() + ")");
				FlightTelemetry.kickSettle(delta, settled, reArm.consecUnsettled(), wasAttempt);
			}
		}
		// 发 ServerboundUseItemPacket("开始蓄力",javap 实证 useItem 无条件发包),
		// 客户端 using + 按住 use 键维持蓄力。
		// 【1.3.17 已删 swing】2026-10-13 速度分析(docs/SPEED-ANALYSIS-20261013.md)铁证:
		// 手飞三趟航班 0 个 swing 包——vanilla 右键蓄力三叉戟本来就不发 swing;自动每踢
		// 齐发 use_item+swing 是踢结算率 48% vs 手飞 90% 的头号嫌疑(定制反作弊对多余
		// 动作包静默丢结算)。烟花路径 fireOneFirework 的 swing 保留(单击使用语义不同,
		// 手动放烟花本来就会挥手)。
		if (!p.getMainHandItem().is(Items.TRIDENT)) return;
		mc.gameMode.useItem(p, InteractionHand.MAIN_HAND);
		if (!p.isUsingItem()) p.startUsingItem(InteractionHand.MAIN_HAND);
		if (!isTridentUse(p)) return;
		holdKickUseKey();
		markKickStarted(p, now);
	}

	/** True only for the actual main-hand trident use, not merely a held trident. */
	static boolean isTridentUse(boolean using, InteractionHand hand, ItemStack main, ItemStack active) {
		return using && hand == InteractionHand.MAIN_HAND && main.is(Items.TRIDENT)
				&& active.is(Items.TRIDENT) && ItemStack.isSameItemSameComponents(main, active);
	}

	private static boolean isTridentUse(LocalPlayer player) {
		return isTridentUse(player.isUsingItem(), player.getUsedItemHand(),
				player.getMainHandItem(), player.getUseItem());
	}

	/**
	 * Our synthetic key must maintain an existing charge, never initiate a new
	 * vanilla two-hand use. Vanilla may fail the main-hand trident locally and
	 * then consume usable offhand food; this gate belongs to automatic flight,
	 * independently of whether the optional manual cadence is enabled.
	 */
	public static boolean interceptVanillaUseStart(Minecraft minecraft) {
		FlightController owner = useOwner;
		if (owner == null) return false;
		if (minecraft == null || owner.mc != minecraft || minecraft.player != owner.flightPlayer
				|| !LocalFlightManager.isRunning()
				|| (owner.phase != Phase.ASCEND && owner.phase != Phase.CRUISE)) {
			owner.releaseKickUseKey();
			return false;
		}
		return owner.kickUseKeyHeld || owner.handoffUseBarrier;
	}

	private void holdKickUseKey() {
		useOwner = this;
		handoffUseBarrier = false;
		kickUseKeyHeld = true;
		FlightTelemetry.autoKeyUse(true);
		mc.options.keyUse.setDown(true);
	}

	private void releaseKickUseKey() {
		handoffUseBarrier = false;
		if (kickUseKeyHeld) {
			kickUseKeyHeld = false;
			FlightTelemetry.autoKeyUse(false);
			mc.options.keyUse.setDown(false);
		}
		if (useOwner == this) useOwner = null;
	}

	/** Timestamp is observed separately from LocalFlightManager's authorization/quote path. */
	public static void noteDiagnosticServerMotion(long now) {
		lastDiagnosticQuoteAt = now;
	}

	/** Network-thread signal; the client tick consumes it without touching packet order. */
	public void noteServerPositionCorrection(long nowMs) {
		pendingServerCorrectionAt = nowMs;
	}

	/** 服务器速度包到达(客户端处理包的线程):只喂给出脚门更新服务端速度估计,不碰包顺序。 */
	public void noteServerMotion(long nowMs, double spdMps) {
		cruiseGate.onServerMotion(nowMs, spdMps);
		// r9:比客户端上一拍的速度高出一截 = 这个速度包带着推力(只记一个旗,状态机归主循环);
		// 不能拿上一个速度包当参照:服务端每脚都回包,速度相近
		if (spdMps - cruiseGate.lastClientSpeed() >= CruiseKickBurst.BOOST_GAIN_MPS) serverBoostSeen = true;
	}

	/** 服务器竖直冲量包到达(网络线程)：只记录，状态机归客户端主循环。 */
	public void noteTakeoffMotionVy(double vy) {
		takeoffMotionVy = Math.max(takeoffMotionVy, vy);
	}

	private void markKickStarted(LocalPlayer p, long now) {
		kicking = true;
		kickStartedAt = now;
		lastKickAt = now;
		currentKickIvlMs = drawKickIvlMs(now);
		boolean takeoffKick = riptideMode && phase == Phase.ASCEND;
		if (takeoffKick) takeoffKickAttemptCount++;
		currentHoldMs = takeoffKick
				? TakeoffChargeGate.takeoffHoldMs((long) par.takeoffHoldMs)
				: (plannedHoldMs > 0 ? plannedHoldMs : KickJitter.holdMs(par, kickRng));
		plannedHoldMs = 0;
		if (!takeoffKick) {
			if (currentHoldMs <= 0) currentHoldMs = (long) par.riptideHoldMs;
			currentHoldMs = cruiseRecovery.capHold(currentHoldMs);
			currentHoldMs = cruiseEntry.capHold(currentHoldMs);
		}
		// 只在真正起蓄后分组。间隔仍从起蓄算，下一脚还须满足跨拍重启条件。
		if (burstKick && riptideMode && phase == Phase.CRUISE) {
			currentHoldMs = CruiseKickBurst.HOLD_MS;
			currentKickIvlMs = CruiseKickBurst.IVL_MS;
			if (p.isFallFlying() && !reArm.relaying()) {
				Vec3 velocity = p.getDeltaMovement();
				double speed = Math.hypot(velocity.x, velocity.z) * 20.0;
				CruiseKickBurst.Trial trial = cruiseBurst.startTrial(now, cruiseGate.pending(), speed,
						p.getY() - cruiseY, horizDist(p, target));
				if (trial != CruiseKickBurst.Trial.NONE) {
					currentHoldMs = trial.holdMs;
					FlightTelemetry.op("cruise_first_trial", String.format(java.util.Locale.ROOT,
							"n=%d at=%d group=%s speed=%.2f hold_ms=%d", kickCount + 1, now, trial, speed, currentHoldMs));
				}
			}
		}
		if (takeoffKick) {
			takeoffChargeGate.begin(now, currentHoldMs > 0 ? currentHoldMs : (long) par.riptideHoldMs);
		}
		// 新踢 supersede 旧 coast:极限循环下起踢可能仍在上轮 coast 窗内,本周期重新接管蓄力
		coastUntil = -1;
		kickStartDamage = p.getMainHandItem().isEmpty() ? -1 : p.getMainHandItem().getDamageValue();
		kickHvPeak = 0;
		kickCount++;
		dbg("[踢] start(开始蓄力) @" + now % 100000 + "ms 客户端using=" + p.isUsingItem()
				+ " 三叉戟剩余=" + (p.getMainHandItem().isEmpty() ? "?"
				: (p.getMainHandItem().getMaxDamage() - p.getMainHandItem().getDamageValue()) + "/" + p.getMainHandItem().getMaxDamage()));
	}

	/** 结束一次蓄力:★核心修复——必须走 gameMode.releaseUsingItem(先发 RELEASE_USE_ITEM
	 * 包再清实体状态,反编译实证)。旧代码直接调 p.releaseUsingItem()(实体方法,零网络包),
	 * 服务端永远收不到「释放」→ 激流强化永不结算 → 〇.9.11 前所有踢全部无效。 */
	private void stopKick(LocalPlayer p) {
		stopKick(p, false);
	}

	private void stopKick(LocalPlayer p, boolean completedCharge) {
		long nowMs = System.currentTimeMillis();
		if (takeoffChargeGate.reservedForEntry()) takeoffChargeGate.reset();
		boolean wasKicking = kicking;
		long heldMs = kickStartedAt > 0 ? nowMs - kickStartedAt : -1;
		int itemUseTicks = p.getTicksUsingItem();
		// 视觉假蓄力先清(纯清除,零物品回调,不发包):否则下面真释放会为服务器没见过的 use 误发包;
		// 真踢进行中不碰 using(归真释放)。
		if (fakeVisualActive && !kicking) {
			fakeVisualActive = false;
			fakeVisualEnd = System.currentTimeMillis();
			clearVisualUsing(p);
		} else {
			fakeVisualActive = false;
		}
		// 垂直激流沿正上方释放。巡航沿用上一拍的高度控制角，包括水平的 0°。
		boolean verticalTakeoffRelease = wasKicking && phase == Phase.ASCEND && riptideMode && completedCharge;
		if (verticalTakeoffRelease) {
			p.setXRot(-90f);
			// Send the look update before RELEASE_USE_ITEM so the server uses this pitch for the impulse.
			p.connection.send(new ServerboundMovePlayerPacket.Rot(
					p.getYRot(), -90f, p.onGround(), p.horizontalCollision));
		} else if (wasKicking && phase == Phase.CRUISE) {
			p.setXRot((float) currentCruisePitchDeg);
		} else if (wasKicking && par.kickReleasePitchDeg != 0) {
			p.setXRot((float) par.kickReleasePitchDeg);
		}
		boolean sentRelease = wasKicking && isTridentUse(p);
		var releaseProbe = wasKicking && riptideMode ? FlightProbe.release(nowMs, p, probeStage(),
				completedCharge, itemUseTicks, currentHoldMs, burstKick, cruiseGate.pending()) : null;
		boolean takeoffRelease = wasKicking && phase == Phase.ASCEND
				&& riptideMode && completedCharge && sentRelease;
		if (takeoffRelease) {
			takeoffReleaseAt = nowMs;
			takeoffMotionVy = 0;
		}
		if (sentRelease) {
			FlightTelemetry.markRelease("stopKick");   // 1.3.18 诊断:本踢正常释放
			try {
				mc.gameMode.releaseUsingItem(p);
			} finally {
				releaseKickUseKey();
				kicking = false;
			}
		}
		if (wasKicking && phase == Phase.ASCEND && riptideMode) {
			if (completedCharge && sentRelease) {
				takeoffChargeGate.released(nowMs, p.tickCount);
				takeoffReleaseCount++;
			}
			else takeoffChargeGate.reset();
		}
		// 模拟按住的 use 键必须一起松
		releaseKickUseKey();
		kicking = false;
		kickStartedAt = -1;
		if (sentRelease) {
			lastKickReleaseAt = nowMs;   // Only an actual trident release satisfies the starvation watchdog.
			lastReleaseTick = p.tickCount;
		}
		dbg("[踢] release sent=" + sentRelease + " 实际蓄力=" + heldMs + "ms itemTicks=" + itemUseTicks);
		if (wasKicking && !sentRelease) {
			FlightTelemetry.op("kick_empty", String.format(java.util.Locale.ROOT,
					"held=%d recovery=%s using=%s hand=%s use_item=%s ticks=%d spin=%s key=%s ff=%s",
					heldMs, cruiseRecovery.active(), p.isUsingItem(), p.getUsedItemHand(),
					p.getUseItem().getItem(), p.getTicksUsingItem(), p.isAutoSpinAttack(),
					kickUseKeyHeld, p.isFallFlying()));
			kickStartDamage = -1;
			Vec3 velocity = p.getDeltaMovement();
			FlightTelemetry.kickRelease(kickCount, heldMs, false, p.isAutoSpinAttack(),
					Math.hypot(velocity.x, velocity.z) * 20.0, kickHvPeak, horizDist(p, target),
					reArm.relaying(), reArm.attempt(), p.getY(), p.isFallFlying(), 0, currentKickIvlMs, releaseProbe);
			return;
		}
		if (sentRelease) {
			// 真踢释放:进 coast,服务端旋转突进动量带着走(下次遥测应见速度尖峰)。
			// 【已删 2026-09-13】旧版在这里补一次本地突进音效 —— 它无条件播而服务端未必结算,
			// 听感“放成功了”实际没进旋转;现在只信服务端诚实回报的 spin 旗与耐久Δ。
			coastUntil = nowMs + (long) par.kickCoastMs;
			// 只把「真的发出去了 RELEASE」的算进存活判据(using 已被别处清掉时这一发是空踢)
			reArm.noteRelease();
			Vec3 rv = p.getDeltaMovement();
			double hvMps = Math.hypot(rv.x, rv.z) * 20.0;
			// r8:这一脚的冲量还没被速度包带回,出脚门按「60 × 之后的客户端速度/出脚时速度」记账
			if (phase == Phase.CRUISE) {
				cruiseGate.onRelease(nowMs, hvMps);
				FlightTelemetry.op("cruise_gate_release", String.format(java.util.Locale.ROOT,
						"vs_est=%.1f landing=%.1f held_ms=%d extra_ms=%d pending=%d ratio=%.4f",
						cruiseGate.lastEstimate(), cruiseGate.lastLanding(), heldMs,
						heldMs - currentHoldMs, cruiseGate.pending(), cruiseGate.recentRatio()));
				if (burstKick) {
					FlightTelemetry.op("cruise_burst_release", String.format(java.util.Locale.ROOT,
							"hv=%.1f pending=%d held_ms=%d", hvMps, cruiseGate.pending(), heldMs));
				}
			}
			// 推力增益(1.3.4):自上一发释放以来的峰值 − 上一发释放时速度 = 这一脚实得多少 m/s。
			double impulse = (lastReleaseHv >= 0 && impulsePeak >= 0) ? impulsePeak - lastReleaseHv : 0;
			// 1.3.5:实得推力>15 且本窗没被接替抬速(抬速会假阳性)→ 服务端在结算 = 恢复证据。
			// 与 spin 旗互补(spin 旗在本服会长时间沉默/滞后);命中即撤接替。
			if (impulse > 15 && !liftSinceLastRelease) {
				int wasAttempt = reArm.attempt();
				if (reArm.noteAlive(nowMs)) {
					dbg("[踢] 实得推力+ " + Math.round(impulse) + "m/s:服务端恢复结算");
					relayOffTelemetry("impulse", wasAttempt, p, nowMs);
				}
			}
			liftSinceLastRelease = false;
			lastReleaseHv = hvMps;
			impulsePeak = hvMps;
			// 耐久Δ此处不判(服务端还没结算,读到的必是旧值)——改由下一发起踢时采样,
			// 见 startKick 顶部「上一发结算判定」;kickStartDamage 保留到下一发起踢。
			dbg("[踢] 进入 coast " + par.kickCoastMs + "ms(让行动量) 水平="
					+ String.format(java.util.Locale.ROOT, "%.0f", hvMps) + "m/s 本踢峰值="
					+ String.format(java.util.Locale.ROOT, "%.0f", kickHvPeak) + "m/s 推力+"
					+ String.format(java.util.Locale.ROOT, "%.0f", impulse) + "m/s spin=" + p.isAutoSpinAttack());
			if (riptideMode) {
				FlightTelemetry.kickRelease(kickCount, heldMs, sentRelease, p.isAutoSpinAttack(),
						hvMps, kickHvPeak, horizDist(p, target), reArm.relaying(), reArm.attempt(),
						p.getY(), p.isFallFlying(), impulse, currentKickIvlMs, releaseProbe);
			}
			if (phase == Phase.CRUISE) {
				CruiseRecoveryBurst.End recoveryEnd = cruiseRecovery.noteRelease(completedCharge);
				if (recoveryEnd != CruiseRecoveryBurst.End.NONE) logCruiseRecoveryEnd(recoveryEnd, p, nowMs);
				CruiseEntryBurst.End entryEnd = cruiseEntry.noteRelease(completedCharge);
				if (entryEnd != CruiseEntryBurst.End.NONE) logCruiseEntryEnd(entryEnd, p, nowMs);
			}
		}
	}

	/**
	 * 巡航三叉戟视觉蓄力(纯本地视觉,零网络包):只调 LivingEntity.start/stopUsingItem,
	 * 绝不走 gameMode/connection。开关在 FindConfig.localTridentVisual,卡顿可关。
	 */
	private void tickTridentVisual(LocalPlayer p, long now) {
		var cfg = OledaFind.config();
		if (!riptideMode || cfg == null || !cfg.localTridentVisual) {
			if (fakeVisualActive && !kicking) {
				fakeVisualActive = false;
				fakeVisualEnd = now;
				clearVisualUsing(p);
			}
			return;
		}
		// 真踢蓄力期间 using 归真踢,不碰
		if (kicking) return;
		if (fakeVisualActive) {
			// 渲染器旗标门:第一人称使用姿势要求同步的 using-FLAGS(客户端 startUsingItem
			// 会跳过),每 tick 手动同步,纯本地视觉。
			cn.oleda.find.mixin.G flags = (cn.oleda.find.mixin.G) p;
			flags.oledaSetLivingEntityFlag(1, true);
			flags.oledaSetLivingEntityFlag(2, false);
			if (now - fakeVisualStart >= TRIDENT_VISUAL_HOLD_MS) {
				clearVisualUsing(p);
				fakeVisualActive = false;
				fakeVisualEnd = now;
			}
			return;
		}
		// 1.3.18:视觉间隔取 max(原 1500, par.kickVisualSuppressMs)。下发档缺省 2000 > 抖动
		// 节拍(850-1000),于是健康巡航期间视觉假蓄力**永不启动** —— 既不再制造 using 态抖动,
		// 也省掉每帧的假姿势维护。运镜暂停/接替期(踢停了)仍会照常摆姿势。
		long visualGapNeed = Math.max(TRIDENT_VISUAL_GAP_MS, (long) par.kickVisualSuppressMs);
		if (!p.isUsingItem() && (fakeVisualEnd < 0 || now - fakeVisualEnd >= visualGapNeed)) {
			// 主手不是三叉戟不做视觉(零发包,但别摆错武器)
			var main = p.getMainHandItem();
			if (main.isEmpty() || !main.is(Items.TRIDENT)) {
				fakeVisualEnd = now;
				return;
			}
			p.startUsingItem(InteractionHand.MAIN_HAND);
			fakeVisualActive = true;
			fakeVisualStart = now;
		}
	}

	/**
	 * 视觉假蓄力的纯清除(实体方法)。
	 *
	 * <p>1.3.18:这里也打诊断标记 —— 代码考古一直认为「实体方法零网络包」,但 22:42 航班实测
	 * 每踢多出 1-2 个 release_use(3,1,3,1 交替)。若它们其实来自这里,下一个 release_use
	 * 包就会带 `src=visual-stop`,一个航班即可结案(见 FlightTelemetry.markRelease)。
	 */
	private static void clearVisualUsing(LocalPlayer p) {
		if (isTridentUse(p)) {
			FlightTelemetry.markRelease("visual-stop");
			p.stopUsingItem();
		}
	}

	/** 流程收尾:清掉视觉蓄力(null 安全,实体方法,不发包)。 */
	public void cancelVisual(LocalPlayer p) {
		if (!fakeVisualActive || kicking) return;
		fakeVisualActive = false;
		fakeVisualEnd = System.currentTimeMillis();
		if (p != null && isTridentUse(p)) p.stopUsingItem();
	}

	/**
	 * 中止/应急统一清理:真踢与视觉假蓄力一起释放,防 using 残留。
	 * stopKick 内部已处理 visual 先清再真释放的顺序,不额外发错包。
	 */
	public void forceCleanup(LocalPlayer p) {
		if (p == null) {
			releaseKickUseKey();
			takeoffUseHandoff.reset();
			takeoffServerUseCleared = false;
			takeoffChargeGate.reset();
			kicking = false;
			fakeVisualActive = false;
			return;
		}
		try {
			stopKick(p);
			takeoffUseHandoff.reset();
			takeoffServerUseCleared = false;
			takeoffChargeGate.reset();
		} catch (RuntimeException ignored) {
			releaseKickUseKey();
			takeoffUseHandoff.reset();
			takeoffServerUseCleared = false;
			if (isTridentUse(p)) clearVisualUsing(p);
			kicking = false;
			fakeVisualActive = false;
		}
	}

	/** 蓄力视觉是否激活中(真踢蓄力或纯本地视觉蓄力)。 */
	public boolean isChargeVisualActive() {
		return kicking || fakeVisualActive;
	}

	/**
	 * 本周期踢间隔(1.3.17):人形抖动区间启用时按区间均匀抽取(与踢频 A/B 互斥,jitter 优先);
	 * 未启用回退基础间隔。抽取发生在 startKick,
	 * 本周期内 tickCruiseKick 的间隔门用的就是这个值(每周期只抽一次,门不会逐 tick 漂移)。
	 */
	private long drawKickIvlMs(long now) {
		long j = KickJitter.intervalMs(par, kickRng);
		long base = j > 0 ? j : (long) par.cruiseKickIntervalMs;
		return cruiseEntry.capInterval(cruiseRecovery.capInterval(base));
	}

	private void consumeServerCorrection(LocalPlayer p, long now) {
		long signalAt = pendingServerCorrectionAt;
		if (signalAt <= 0 || signalAt == consumedServerCorrectionAt) return;
		consumedServerCorrectionAt = signalAt;
		if (!riptideMode || phase != Phase.CRUISE) return;
		double distXz = horizDist(p, target);
		if (distXz <= Math.max(500.0, par.approachRadius)) return;
		// 出脚门跟着服务端校正走:清零后估计归零(恢复档的第一脚不用等估计衰减);
		// 保留速度的校正按客户端当前速度算。不依赖恢复档的冷却判定。
		cruiseGate.onServerCorrection();
		// 即使保留速度，当前周期也已中断。撤掉实验额外持握，低速时继续由恢复档接管。
		if (kicking && burstKick) currentHoldMs = CruiseKickBurst.HOLD_MS;
		// r15（2026-12-15）：只有真把速度清掉的校正才开恢复档。14:03 那趟 35.94 秒的校正
		// 速度还有 320（保留速度的位置包），它开了恢复档 0.25 秒自退，却把冷却吃掉；0.4 秒后
		// 真拉回（速度 0）开不了恢复档 → 改走连踢档 → 0.4 秒后「速度塌陷」看门狗误触发
		// relay_on，下一脚被推到 0.45 秒后（t200 3.35 秒）。保留速度的校正本来就不需要恢复档。
		Vec3 current = p.getDeltaMovement();
		double speedMps = Math.hypot(current.x, current.z) * 20.0;
		if (speedMps >= RECOVERY_START_MAX_MPS) return;
		if (cruiseRecovery.active()) {
			int previousKicks = cruiseRecovery.kicks();
			if (cruiseRecovery.restartAfterCorrection(now)) {
				FlightTelemetry.op("cruise_recovery_rebuild", String.format(java.util.Locale.ROOT,
						"previous_kicks=%d speed=%.1f", previousKicks, speedMps));
			}
			return;
		}
		if (!cruiseRecovery.start(now)) return;
		cruiseBurst.noteRecovery(now);
		if (kicking) {
			burstKick = false;
			currentHoldMs = cruiseRecovery.capHold(currentHoldMs);
		}
		if (currentKickIvlMs > 0) {
			currentKickIvlMs = cruiseEntry.capInterval(cruiseRecovery.capInterval(currentKickIvlMs));
		}
		FlightTelemetry.op("cruise_recovery_start", String.format(java.util.Locale.ROOT,
				"signal_age_ms=%d dist=%.0f speed=%.1f interval=%d hold=%d burst_limit=%d",
				Math.max(0, now - signalAt), distXz, speedMps,
				CruiseRecoveryBurst.INTERVAL_MS, CruiseRecoveryBurst.HOLD_MS, cruiseBurst.limit(now)));
		box("[巡航] 服务器位置校正 → 恢复档 " + CruiseRecoveryBurst.INTERVAL_MS + "ms/"
				+ CruiseRecoveryBurst.HOLD_MS + "ms，每轮最多 " + CruiseRecoveryBurst.MAX_KICKS
				+ " 脚，恢复总限时 " + CruiseRecoveryBurst.MAX_MS + "ms");
	}

	private void logCruiseRecoveryEnd(CruiseRecoveryBurst.End reason, LocalPlayer p, long now) {
		Vec3 current = p.getDeltaMovement();
		double speedMps = Math.hypot(current.x, current.z) * 20.0;
		FlightTelemetry.op("cruise_recovery_end", String.format(java.util.Locale.ROOT,
				"reason=%s speed=%.1f kicks=%d", reason, speedMps, cruiseRecovery.kicks()));
		dbg("[巡航] 恢复档结束 reason=" + reason + " speed=" + Math.round(speedMps)
				+ "m/s kicks=" + cruiseRecovery.kicks());
	}

	private void startCruiseEntry(LocalPlayer p, long now) {
		if (!riptideMode || !cruiseEntry.start(now)) return;
		if (takeoffChargeGate.reservedForEntry()) currentHoldMs = cruiseEntry.capHold(currentHoldMs);
		// 首踢仍沿用起飞周期抽到的间隔；进巡航时立刻压到入场快档，避免白等一个长间隔。
		if (currentKickIvlMs > 0) {
			currentKickIvlMs = cruiseEntry.capInterval(currentKickIvlMs);
		}
		Vec3 current = p.getDeltaMovement();
		double speedMps = Math.hypot(current.x, current.z) * 20.0;
		FlightTelemetry.op("cruise_entry_start", String.format(java.util.Locale.ROOT,
				"speed=%.1f interval=%d hold=%d max_ms=%d max_kicks=%d",
				speedMps, CruiseEntryBurst.INTERVAL_MS, CruiseEntryBurst.HOLD_MS,
				CruiseEntryBurst.MAX_MS, CruiseEntryBurst.MAX_KICKS));
		dbg("[巡航] 入场快档 start speed=" + Math.round(speedMps) + "m/s "
				+ CruiseEntryBurst.INTERVAL_MS + "ms/" + CruiseEntryBurst.HOLD_MS + "ms");
	}

	private void logCruiseEntryEnd(CruiseEntryBurst.End reason, LocalPlayer p, long now) {
		Vec3 current = p.getDeltaMovement();
		double speedMps = Math.hypot(current.x, current.z) * 20.0;
		FlightTelemetry.op("cruise_entry_end", String.format(java.util.Locale.ROOT,
				"reason=%s speed=%.1f kicks=%d", reason, speedMps, cruiseEntry.kicks()));
		dbg("[巡航] 入场快档结束 reason=" + reason + " speed=" + Math.round(speedMps)
				+ "m/s kicks=" + cruiseEntry.kicks());
	}

	/**
	 * 巡航极限循环(全天气,定制服自定义包实现):按需发起蓄力释放,每 0.8s 一次真踢拿
	 * 服务端推力(本地突进音效+耐久Δ/spin 日志);释放后进 0.25s coast 让推力落地。
	 * 雨天门已删除(起飞踢实证服务端全天气结算);原版 spin 强度门已删除(本服激流强化
	 * 是独立附魔,原版强度恒为 0,用它做门=巡航永不踢=无声/无耗/无旋转状态)。
	 * 安全门保留:主手三叉戟 + 耐久>5%(空 release 会抛矛,与 GearCheck 红线同口径)。
	 */
	private void tickCruiseKick(LocalPlayer p, long now) {
		if (kicking) return;
		// ── 服务端停止结算检测 ──
		// 慢通道(2026-09-19):踢照发但 spin 旗持续沉默 + 沉默期 ≥2 发确认未结算 → 重触发。
		// r9:连踢后等服务端交出速度的那段时间不算沉默(见 CruiseKickBurst.inAnswerGrace)
		if (!burstAnswerGrace(now) && reArm.shouldReArm(now, kickAliveTimeoutMs, KICK_DEAD_RELEASES)) {
			probe.blocked = "rearm";
			enterReArm(p, now, "spin 沉默超时");
			return;
		}
		// 间隔门用本周期抽到的值(startKick 时抽取;首踢前还没抽过 → 回退基础间隔)。
		long ivl = currentKickIvlMs > 0 ? currentKickIvlMs : (long) par.cruiseKickIntervalMs;
		if (now - lastKickAt < ivl) {
			probe.blocked = "interval";
			return;
		}
		// 真踢接管:先纯清除视觉蓄力(零物品回调),免两者抢 using
		if (fakeVisualActive) {
			clearVisualUsing(p);
			fakeVisualActive = false;
			fakeVisualEnd = now;
		}
		if (p.isUsingItem()) {
			probe.blocked = "using";
			return;
		}
		var main = p.getMainHandItem();
		if (main.isEmpty() || !main.is(Items.TRIDENT)) {
			probe.blocked = "item";
			return;
		}
		// 耐久门(替代原版强度门):≤5% 不踢(抛矛风险),达标即信 GearCheck 的 riptideMode 判定
		int maxDmg = main.getMaxDamage();
		double pct = maxDmg <= 0 ? 1.0 : (double) (maxDmg - main.getDamageValue()) / maxDmg;
		if (pct <= GearCheck.DURABILITY_MIN_PCT) {
			probe.blocked = "durability";
			return;
		}
		// r8 出脚门:预计松手时「这一脚结算后的服务端速度」仍会超线就不开始蓄力(提前量不够
		// 只会多蓄一会;真正的把关在松手前的 CruiseKickGate.allowsRelease)。
		Vec3 gateVelocity = p.getDeltaMovement();
		double gateHvm = Math.hypot(gateVelocity.x, gateVelocity.z) * 20.0;
		// 连踢上限按本趟最近几次恢复调整。
		burstKick = CruiseKickBurst.ENABLED && burstMode();
		if (burstKick) {
			if (!cruiseBurst.allowsKick(now, cruiseGate.pending(), gateHvm)) {
				probe.blocked = "burst_full";
				return;
			}
			if (cruiseGate.pending() == 0) {
				FlightTelemetry.op("cruise_burst_start", String.format(java.util.Locale.ROOT,
						"hvm=%.1f limit=%d", gateHvm, cruiseBurst.limit(now)));
			}
		} else {
			// r10:提前量用这一拍预抽的持握(+30ms 余量),蓄力到点正好到放行线
			long plannedHold = plannedCruiseHold();
			if (!cruiseGate.allowsStart(now, gateHvm, gateVelocity.y * 20.0, plannedHold + 30L)) {
				probe.blocked = "gate_start";
				return;
			}
			FlightTelemetry.op("cruise_gate_start", String.format(java.util.Locale.ROOT,
					"vs_est=%.1f hvm=%.1f landing=%.1f blocked_ticks=%d pending=%d lead_ms=%d",
					cruiseGate.lastEstimate(), gateHvm, cruiseGate.lastLanding(), cruiseGate.takeBlockedTicks(),
					cruiseGate.pending(), plannedHold + 30L));
		}
		lastKickAt = now;
		startKick(p, now);
	}

	/**
	 * 服务端停止激流结算 → 自动重触发(2026-09-19,用户报告的老问题;2026-10-10 加快):
	 * 暂停踢发送(首次 1 个踢间隔=800ms,连续失败按 2/3/4 递进封顶,见 {@link KickReArm}),
	 * 暂停结束后第一发踢走既有 startKick 全链路,把激流重新触发起来;随后每一发的结算结果
	 * 由耐久Δ 在下一发起踢时确认(命中即 relay_off 恢复)。接替期内速度由接替保底兜着。
	 *
	 * <p>只动计时与纯本地视觉,不发任何包:真踢此刻必不在进行中(踢循环起手就挡了 kicking),
	 * 残留的只可能是巡航视觉假蓄力 —— 它必须走 stopUsingItem 纯清除,绝不能走
	 * gameMode.releaseUsingItem 给服务端补发它没见过的 RELEASE(与 stopKick 同规矩)。
	 */
	/** 下一脚从开始蓄力到松手要多久(出脚门的提前量):各档持握上限里取最大再留 100ms。 */
	private long nextHoldLeadMs() {
		long hold = Math.max(currentHoldMs, (long) par.riptideHoldMs);
		hold = Math.max(hold, (long) par.kickHoldJitterMaxMs);
		hold = Math.max(hold, Math.max(CruiseRecoveryBurst.HOLD_MS, CruiseEntryBurst.HOLD_MS));
		return hold + 100L;
	}

	/**
	 * r10:预抽下一次起 Kick 的蓄力时长(人形抖动 + 恢复/入场档压缩),供出脚门算提前量,
	 * 并由 {@link #markKickStarted} 原样使用,保证「预抽的」和「实际蓄的」一致。
	 */
	private long plannedCruiseHold() {
		long hold = KickJitter.holdMs(par, kickRng);
		if (hold <= 0) hold = (long) par.riptideHoldMs;
		hold = cruiseRecovery.capHold(hold);
		hold = cruiseEntry.capHold(hold);
		plannedHoldMs = hold;
		return hold;
	}

	/** 连踢档生效的窗口:纯激流巡航的平飞段;恢复档/入场快档那几脚仍走 r8 出脚门。 */
	private boolean burstMode() {
		return riptideMode && phase == Phase.CRUISE && !cruiseRecovery.active() && !cruiseEntry.active();
	}

	/** 连踢后等服务端交出速度的那段时间,不按「spin 沉默」判失效。 */
	private boolean burstAnswerGrace(long now) {
		return CruiseKickBurst.inAnswerGrace(cruiseGate.pending(), now - lastKickReleaseAt);
	}

	private void enterReArm(LocalPlayer p, long now, String reason) {
		long silent = reArm.silentMs(now);
		int released = reArm.releasesSinceAlive();   // enterReArm 会清零,须先取
		int consec = reArm.consecUnsettled();
		long until = reArm.enterReArm(now, (long) par.cruiseKickIntervalMs, par.reArmFirstPauseIntervals);
		long pause = until - now;
		// 暂停期间不摆蓄力姿势:视觉假蓄力纯本地清掉(零发包)
		if (fakeVisualActive) {
			fakeVisualActive = false;
			fakeVisualEnd = now;
			clearVisualUsing(p);
		}
		releaseKickUseKey();
		// 暂停一结束立刻踢(不等下一轮完整间隔)
		lastKickAt = until - (long) par.cruiseKickIntervalMs;
		dbg("[踢] 重触发(" + reason + "):激流沉默 " + silent + "ms(期间 " + released
				+ " 次释放未结算,连续未结算=" + consec + ")→ 暂停 " + pause + "ms 后重踢(第 "
				+ reArm.attempt() + " 次)");
		FlightTelemetry.relayOn(reason, silent, released, consec, pause, reArm.attempt(),
				p.getX(), p.getZ(), horizDist(p, target));
	}

	/** 接替恢复收尾遥测:带本段接替时长与净推进格数(复盘拒绝态代价与恢复点用)。 */
	private void relayOffTelemetry(String reason, int attemptBefore, LocalPlayer p, long now) {
		long epMs = relayEpisodeStart > 0 ? now - relayEpisodeStart : 0;
		double covered = relayEpisodeStart > 0 ? relayEpisodeStartDist - horizDist(p, target) : 0;
		FlightTelemetry.relayOff(reason, attemptBefore, epMs, covered);
	}

	// ── 推进机制:烟花(bot fireOneFirework + 15s 节奏 L1861-1869;0907 快速段 5s 提速) ──

	private void tickFirework(LocalPlayer p, long now) {
		double d = horizDist(p, target);
		if (d <= par.nearDisableDist) return;
		// 0908:快档门槛 500→150(本地目标多 <500 格,中短程也要 5s 节奏,15s 衰减太狠=慢)
		long interval = d > par.fireworkFastDist ? (long) par.fireworkIntervalFastMs : (long) par.fireworkIntervalMs;
		if (now - lastFireworkAt < interval) return;
		fireOneFirework(p, now);
	}

	private void fireOneFirework(LocalPlayer p, long now) {
		int slot = findFireworkSlot(p);
		if (slot < 0) {
			phase = Phase.EMERGENCY;
			message = "烟花耗尽";
			return;
		}
		swapToSlot(p, slot);
		mc.gameMode.useItem(p, InteractionHand.MAIN_HAND);
		p.swing(InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, true);
		lastFireworkAt = now;
		dbg("[烟花] 点火 slot=" + slot + " 剩余≈" + GearCheckAccess.countItem(p, Items.FIREWORK_ROCKET));
	}

	// ── 停滞看门狗(bot L2003-2026:30s 窗口水平均速,dist>500 才判,2 窗确认) ──

	private void tickStall(LocalPlayer p, long now, double distXz, double stallMps) {
		if (stallWindowStart == 0) return;
		// 接替期豁免(1.3.7):服务器拒绝态里的爬行/趴窝不是我们的停滞 —— 夜航两趟好飞
		// 死在恢复窗口前 ~20s(2026-10-10 实证:5 趟全部 ~105s 进拒绝、~180-205s 恢复),
		// 正是本看门狗掐的。接替期的失控改由「接替单段上限」兜底(见 tickCruise)。
		if (reArm.relaying()) {
			stallWindowStart = now;
			stallAnchor = p.position();
			stallTripped = false;
			return;
		}
		if (now - stallWindowStart < 30_000L) return;
		if (distXz > STALL_MIN_DIST && stallAnchor != null) {
			Vec3 d = p.position().subtract(stallAnchor);
			double movedH = Math.sqrt(d.x * d.x + d.z * d.z);
			double mps = movedH / ((now - stallWindowStart) / 1000.0);
			if (mps < stallMps) {
				if (stallTripped) {
					phase = Phase.FAILED;
					message = "巡航停滞(" + (riptideMode ? "激流" : "烟花") + "模式 水平均速 "
							+ Math.round(mps) + " m/s < " + Math.round(stallMps) + ")";
					return;
				}
				stallTripped = true;
			} else {
				stallTripped = false;
			}
		}
		stallAnchor = p.position();
		stallWindowStart = now;
	}

	/** Low frequency, observation only: no velocity write and no authorization changes. */
	private void tickCruiseDropDiagnostic(LocalPlayer player, long now, double speed, double distance) {
		diagnosticCruisePeakMps = Math.max(diagnosticCruisePeakMps, speed);
		if (distance <= Math.max(500, par.slowdownDist) || diagnosticCruisePeakMps < 30
				|| speed >= diagnosticCruisePeakMps * 0.70
				|| now - lastCruiseDropDiagnosticAt < 5_000L) return;
		lastCruiseDropDiagnosticAt = now;
		long quoteAt = lastDiagnosticQuoteAt;
		long quoteAge = quoteAt > 0 ? Math.max(0, now - quoteAt) : -1L;
		String activeUse = !player.isUsingItem() ? "none"
				: player.getUsedItemHand() + "/" + player.getUseItem().getItem();
		String detail = String.format(java.util.Locale.ROOT,
				"speed=%.1f peak=%.1f quote=%.1f quote_age_ms=%d latch=%s active_use=%s kicking=%s item_ticks=%d glide=%s relay=%s coast=%s swap=%s reopen=%d",
				speed, diagnosticCruisePeakMps,
				LocalFlightManager.serverQuoteBlocks(now, QUOTE_STALE_MS) * 20.0, quoteAge,
				assistLatched, activeUse, kicking, player.getTicksUsingItem(), player.isFallFlying(),
				reArm.relaying(), now < coastUntil, ElytraSwap.diagnosticStatus(), fallbackReopenCount);
		System.out.println("[Oleda][flight] 巡航掉速诊断 " + detail);
		box("[巡航掉速] " + detail);
	}

	// ── 遥测(1s 节流) ──────────────────────────────────────────────────────

	private void tickTelemetry(LocalPlayer p, long now) {
		if (!DEBUG || now - lastTelemetryAt < TELEMETRY_MS) return;
		lastTelemetryAt = now;
		Vec3 v = p.getDeltaMovement();
		double dist = horizDist(p, target);
		dbg("[遥测] " + phase + " pos=" + fmtPos(p)
				+ " 速度=(" + String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f", v.x, v.y, v.z) + ")"
				+ " 水平" + String.format(java.util.Locale.ROOT, "%.1f", Math.sqrt(v.x * v.x + v.z * v.z) * 20) + "m/s"
				+ " 距目标" + String.format(java.util.Locale.ROOT, "%.0f", dist)
				+ " y=" + String.format(java.util.Locale.ROOT, "%.0f", p.getY()) + "/" + cruiseY
				+ " yaw=" + String.format(java.util.Locale.ROOT, "%.0f", p.getYRot())
				+ (p.isFallFlying() ? " 滑翔中" : " 未滑翔")
				+ (kicking ? " 踢中" : ""));
	}

	private static String fmtPos(LocalPlayer p) {
		return "(" + String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f", p.getX(), p.getY(), p.getZ()) + ")";
	}

	// ── safeStop(bot safeElytraStop L1207-1233:绝不高空收翼) ───────────────

	/**
	 * 受控缓降:每 tick 钳垂直速度向下、水平归零,直到落地/入水才允许收翼。
	 * 返回 true=已安全落地(调用方可收尾),false=仍在缓降(保持调用)。
	 * 一切 FAILED/abort 路径都必须走这里,绝不直接 stopFallFlying 高空收翼。
	 */
	public boolean safeStopTick(LocalPlayer p) {
		if (p.onGround() || p.isInWater()) {
			if (p.isFallFlying()) p.stopFallFlying();
			return true;
		}
		// 滑翔被服务器取消且未落地:重发展开(限流)
		if (!p.isFallFlying() && !p.onGround()) {
			long now = System.currentTimeMillis();
			if (now - lastReopenAt > 200) {
				p.startFallFlying();
				p.connection.send(new ServerboundPlayerCommandPacket(p,
						ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
				lastReopenAt = now;
			}
		}
		// 缓降:垂直钳 -0.45(不是 -0.5/-0.6):原版只在「下滑速度 > -0.5」时才把 fallDistance
		// 压回 1(Entity.checkFallDistanceAccumulation),钳在门槛上/外会带着累积的坠落距离落地。
		// 水平归零。
		p.setDeltaMovement(0, Math.max(p.getDeltaMovement().y, 0) - 0.45, 0);
		return false;
	}

	// ── 工具 ───────────────────────────────────────────────────────────────

	private double horizDist(LocalPlayer p, BlockPos t) {
		double dx = t.getX() + 0.5 - p.getX();
		double dz = t.getZ() + 0.5 - p.getZ();
		return Math.sqrt(dx * dx + dz * dz);
	}

	/** 以【度】指定俯仰的朝向(2026-10-18 新增):内部转成弧度后交给 {@link #faceTowards}。
	 *  新增它是为了把「度/弧度」在调用点写死, 避免再把 launchPitchDeg(-75°) 这类度数当弧度传。 */
	private void faceTowardsDeg(LocalPlayer p, double x, double z, double pitchDeg) {
		faceTowards(p, x, z, Math.toRadians(pitchDeg), 0, 0);
	}

	private void faceTowards(LocalPlayer p, double x, double z, double pitch) {
		faceTowards(p, x, z, pitch, 0, 0);
	}

	/** 带人形抖动的朝向(1.3.18):yaw/pitch 各加一个小的固定偏移(度)。
	 *  ⚠ 单位契约:本方法的 {@code pitch} 是【弧度】(内部 Math.toDegrees 后交给 setXRot)。
	 *  要传度数请用 {@link #faceTowardsDeg}。2026-10-18 之前有多处把度数直接传进来,
	 *  经 toDegrees 放大后被 MC 取模钳成 ±90°(垂直), 单位错误即由此而来。 */
	private void faceTowards(LocalPlayer p, double x, double z, double pitch, double yawJitterDeg, double pitchJitterDeg) {
		double dx = x - p.getX();
		double dz = z - p.getZ();
		float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz)) + (float) yawJitterDeg;
		p.setYRot(yaw);
		p.setXRot((float) Math.toDegrees(pitch) + (float) pitchJitterDeg);
	}

	private int findTridentSlot(LocalPlayer p) {
		return GearCheckAccess.findItem(p, Items.TRIDENT);
	}

	private int findFireworkSlot(LocalPlayer p) {
		return GearCheckAccess.findItem(p, Items.FIREWORK_ROCKET);
	}

	/**
	 * 服务器记账换槽:hotbar 内直接 setSelectedSlot(自动同步 carried item 包);
	 * 背包槽走 handleContainerInput(SWAP) 让服务端记账——绝不直接改客户端背包内容,
	 * 否则服务端视角主手仍是旧物品,useItem/startUsingItem 会被服务端判定无效。
	 */
	private void swapToSlot(LocalPlayer p, int slot) {
		if (slot < 0) return;
		var inv = p.getInventory();
		if (slot < 9) {
			inv.setSelectedSlot(slot);
			return;
		}
		// 背包槽 9-35:SWAP 到当前 hotbar 槽(button=hotbar 序号,服务端自动对调两槽)
		int hotbar = inv.getSelectedSlot();
		if (hotbar < 0 || hotbar > 8) hotbar = 0;
		mc.gameMode.handleContainerInput(p.inventoryMenu.containerId, slot, hotbar,
				net.minecraft.world.inventory.ContainerInput.SWAP, p);
	}

	/** 简单转发层(避免 GearCheck 直接依赖 Item 条目)。 */
	static final class GearCheckAccess {
		static int findItem(LocalPlayer p, net.minecraft.world.item.Item item) {
			var inv = p.getInventory();
			var items = inv.getNonEquipmentItems();
			for (int i = 0; i < items.size(); i++) {
				if (!items.get(i).isEmpty() && items.get(i).is(item)) return i;
			}
			return -1;
		}

		static int countItem(LocalPlayer p, net.minecraft.world.item.Item item) {
			int n = 0;
			var items = p.getInventory().getNonEquipmentItems();
			for (int i = 0; i < items.size(); i++) {
				var st = items.get(i);
				if (!st.isEmpty() && st.is(item)) n += st.getCount();
			}
			return n;
		}
	}
}
