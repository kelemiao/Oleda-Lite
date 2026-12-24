package cn.oleda.find.localflight;

import cn.oleda.find.FindKeyMappings;
import cn.oleda.find.ChatFeedback;
import cn.oleda.find.OledaFind;
import cn.oleda.find.cinematic.FlightCameraDirector;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * 本地飞行管理器(状态机):
 * IDLE → GEAR_CHECK → TAKEOFF_SCAN → PATH_TO_TAKEOFF → ALIGN → FLY(FlightController)
 *   → (EMERGENCY → RESTOCK → GEAR_CHECK) → ARRIVED / ABORTED
 * 挂在 OledaFind 的 END_CLIENT_TICK。
 *
 * 输入原则(用户 2026-09-03 拍板):不屏蔽玩家输入。仅起飞三步期间注入 jump/sprint
 * (takeoffInputActive 窗口),离地发滑翔包即还输入给玩家,其余时间完全不碰 keyPresses,
 * 由控制器实时纠偏。中断键(右 Alt)随时安全退出。
 *
 * 空中安全(bot safeElytraStop 原则):一切失败/中止路径绝不高空收翼,
 * ABORTED 态持续驱动 controller.safeStopTick() 受控缓降直到落地/入水。
 *
 * 服务器记账原则:穿鞘翅/换手走 SWAP/QUICK_MOVE 包让服务端记账,绝不直接改客户端背包
 * (否则服务端视角主手/胸甲仍是旧物品,滑翔与激流会被服务器判无效)。
 */
public final class LocalFlightManager {

	public enum State {
		IDLE, DISMOUNT, PRE_TRANSIT, WALK_TO_TARGET, GEAR_CHECK, TAKEOFF_SCAN, PATH_TO_TAKEOFF, ALIGN, CINE_ASCENT, FLY, EMERGENCY_GLIDE, RESTOCK, CINE_ARRIVAL, CINE_OUT, ARRIVED, ABORTED
	}

	private static volatile State state = State.IDLE;
	private static String statusLine = "";
	private static GearCheck gearCheck;
	private static BlockPos target;
	/** 指定降落 y（null=无指定，降落时解析目标柱顶面）。 */
	private static Integer specifiedY;
	private static FlightController controller;
	/** ★ 最近一个服务器 motion 包报出的速度(格/拍;0=没见过)。1.3.18「跟随服务器报价」式辅助用:
	 *  辅助目标取「服务器自己报的速度 - 一点余量」,永不超过服务器——这样既吃掉两个报价包之间的
	 *  气动衰减(实测 1.21s 掉 38 m/s),又不会制造「客户端高于服务器模型」的差值而被下一个
	 *  报价包拽回(2026-10-14 实测:刚被辅助抬过的样本拽回率 42-45%,正常巡航只有 1-2%)。 */
	private static volatile double lastServerQuoteBlocks;
	/** 该报价的到达时刻(用于判新鲜度)。 */
	private static volatile long lastServerQuoteAt;
	/** 保存服务器最后一次实际速度，仅供现行动态补速计算。 */
	public static void noteServerMotion(long nowMs, double spdMps) {
		lastServerQuoteBlocks = spdMps / 20.0;
		lastServerQuoteAt = nowMs;
		// r8 出脚门:同一只包也喂给在飞的控制器(服务端速度估计),只读不改包
		FlightController active = controller;
		if (active != null && state == State.FLY) {
			active.noteServerMotion(nowMs, spdMps);
		}
	}

	public static void noteTakeoffMotionVy(double vy) {
		FlightController active = controller;
		if (active != null && (state == State.FLY || state == State.CINE_ASCENT)) {
			active.noteTakeoffMotionVy(vy);
		}
	}

	/** 服务器最近一次报出的速度(格/拍);超过 maxAgeMs 视为过期,返回 0。 */
	public static double serverQuoteBlocks(long nowMs, long maxAgeMs) {
		long at = lastServerQuoteAt;
		if (at <= 0 || nowMs - at > maxAgeMs) return 0.0;
		return lastServerQuoteBlocks;
	}

	private static long stateEnterAt;
	private static boolean dismountShiftPressed;
	private static long lastDismountPacketAt;
	/** Baritone 寻路起止点(给 PATH_TO_TAKEOFF 用)。 */
	private static BlockPos takeoffSpot;
	/** 应急降落目标平台(EMERGENCY_GLIDE 状态用)。 */
	private static BlockPos emergencyPlatform;
	/** 补给服务(聊天指令驱动)。 */
	private static ChatSupplyService supply;
	/** 上次烟花需求量(补给取烟花时用)。 */
	private static int lastFireworkNeeded;
	/** 上次飞行模式(应急补给判断烟花用)。 */
	private static boolean lastModeFirework;
	/**
	 * 本趟是否为激流模式 —— **显式标志位,别再从 statusLine 文本里前缀匹配**。
	 *
	 * <p>2026-09-24 用户抓出的重大 bug:控制器构造时读 `statusLine.startsWith("激流")`
	 * 决定推进方式,而「等待区块加载(起飞点扫描)」「寻找起飞点…(等区块/重试)」这两句
	 * 会把状态行整个覆盖 —— 于是**装备判定明明是激流,实际飞行却建成烟花模式**
	 * (主手换烟花、点火放烟花、速度掉到 100 上下)。传送落到新地点(会走区块等待)必触发。
	 */
	private static boolean modeRiptide = true;
	/** 云仓库回调线程安全消息(主线程消费)。 */
	private static volatile String pendingWarehouseMsg;
	/** 起飞三步输入注入窗口:仅此期间接管 jump/sprint,其余时间不碰玩家输入。 */
	private static boolean takeoffInputActive;
	/** 〇.9.31 定格捕捉进行中;回归揭示已启动(一次到达只调一次 requestReveal)。 */
	private static boolean photoArmed;
	/** 定格捕捉发起时刻(10s 看门狗,超时降级黑幕巡航,不卡死)。 */
	private static long photoArmedAt;
	/** 本趟飞行定格已拍完(成功或超时都置位,一次飞行只拍一次)。 */
	private static boolean photoDone;
	/** 到达切机位前的压黑起点(ms,0=未开始):等黑透再切,机位瞬移不被看见。 */
	private static long arrivalBlackArmedAt;
	/** 起飞锚点:镜头动画在玩家越过动画高度之后才起镜,锚点必须是**起飞那一刻**的脚底/眼高/朝向。 */
	private static Vec3 takeoffAnchorFeet;
	private static double takeoffAnchorEyeY;
	private static float takeoffAnchorYaw;
	private static float takeoffAnchorPitch;
	/** 起飞黑幕:已发起压黑/压黑起点(等全黑再点火,避免拉起镜头拍到玩家本体)。 */
	private static boolean blackoutArmed;
	private static boolean preparationPending;
	private static long blackoutAt;
	private static boolean cineRevealStarted;
	/** 逼近黑幕已启动(进入 APPROACH 即压黑预载目的地,一次飞行只调一次)。 */
	private static boolean approachBlacked;
	/** ABORTED 后的受控缓降标记(落地前持续驱动 safeStopTick)。 */
	private static boolean abortGlideActive;
	/** 滑翔重展限流。 */
	private static long lastReopenAt;
	/** GEAR_CHECK 里刚发出换装点击后的等待拍数（等服务端记账、回验胸甲，见 tickGearCheck）。 */
	private static int equipWaitTicks;
	/** 对准稳定 tick 计数。 */
	private static int alignStableTicks;
	/** 对准重试:本趟内对准失败过的起飞点(扫描时跳过)与已换点次数。 */
	private static final java.util.Set<Long> alignRejected = new java.util.HashSet<>();
	private static int alignRetryCount;
	/** 对准进度看门狗:本段至今离起飞点中心的最近距离,以及它最后一次缩小的时刻。 */
	private static double alignBestDist = Double.MAX_VALUE;
	private static long alignProgressAt;
	/** 起飞日志去重。 */
	private static boolean lastJumpLogged;
	/** 飞行遥测(HUD/遮罩面板用):起点水平距、实时剩余距、平滑速度 m/s。 */
	private static double flightStartDist = -1;
	private static double flightRemainingM = -1;
	/** 模型估时(秒);-1 = 算不出。见 updateFlightTelemetry:按阶段 + 本机历史校准,只做很轻的平滑。 */
	private static double flightEtaSmooth = -1;
	/** 本趟 ETA 用的系数(当前档的历史 / 兜底)与「已为哪一趟、按哪一档打过校准日志」。 */
	private static cn.oleda.find.localflight.FlightEtaModel.Coefficients etaCoefficients;
	private static long etaLoggedFor;
	private static cn.oleda.find.localflight.FlightEtaModel.Coefficients etaLogged;
	private static double flightSpeedMps;
	/** 目标所在维度(短名;null=与玩家当前维度相同)。跨维度时本地飞行先传送到该维度的点位再飞。 */
	private static String targetDimension;
	/** PRE_TRANSIT(2026-09-24):飞行前点位比对选中的传送点(等待落地用)。 */
	private static String preTransitLabel = "";
	/** PRE_TRANSIT 发出去的那条命令(不带斜杠)。传送没生效时用它把该点位记进会话黑名单。 */
	private static String preTransitCommand = "";
	/**
	 * PRE_TRANSIT 等待上限(ms)：命令没生效时白等的时长。
	 *
	 * <p>原为 12s（对齐 bot waitTeleport）。实测生效的传送**平均 0.4~0.6s** 就被位置包抓到
	 * （2026-09-24 七趟日志），12s 是 20 倍余量 —— 代价是「命令没生效」时白等 12s。
	 * 现在点位候选放宽到「全服 phome」（可能有名字被改/没权限的），一次踩空要等 12s 就太贵了，
	 * 收到 5s（≈8 倍余量）。踩空的那条命令还会进本场黑名单，所以最多只贵一次。
	 */
	private static final long PRE_TRANSIT_TIMEOUT_MS = 5_000L;

	/**
	 * 传送后离目标近于此水平距离(格)就不再起飞,直接走过去。
	 *
	 * <p>2026-09-26 用户口径:「不管任何点位,玩家自身点位也好其他点位也好,传送后都需要考虑到距离,
	 * 如果小于一定距离那直接走过去更省时间」。阈值由 20 抬到 30 —— 这数是**算出来的**,
	 * 用今天实测的分段预算:
	 * <ul>
	 *   <li>飞一次的**固定开销** ≈ 7.4s(装备 0.1 + 扫描 0.6 + 对准 0.3 + 上升 3.7 + 下降 2.5 + 逼近 0.2,
	 *       其中上升/下降是 650 巡航高度撑出来的,与距离无关)+ 巡航 d/280;</li>
	 *   <li>走一次 ≈ d / 3.8(男中音实测约 3.5~4 m/s,含绕路开销);</li>
	 *   <li>令两者相等:7.4 + d/280 = d/3.8 ⇒ <b>d ≈ 30 格</b>。</li>
	 * </ul>
	 * 30 以内走更快,30 以外飞更快。
	 */
	private static final double WALK_INSTEAD_DIST = 30.0;
	/** 「走过去」的到达半径(格)与超时(ms)。 */
	private static final double WALK_ARRIVE_RADIUS = 2.0;
	private static final long WALK_TO_TARGET_TIMEOUT_MS = 120_000L;
	/** 就绪后最多再重发两次；等待本身由 Baritone 世界/区块状态驱动，不使用固定延时。 */
	private static final int WALK_REPATH_MAX = 2;
	private static final WalkRetryGate walkRetryGate = new WalkRetryGate(WALK_REPATH_MAX);
	private static final long WALK_STALL_TIMEOUT_MS = 10_000L;
	private static final WalkProgressWatchdog walkProgressWatchdog =
			new WalkProgressWatchdog(WALK_STALL_TIMEOUT_MS, 0.5);
	private static BlockPos walkTarget;
	/** 走到目标那一段出发时的距离(格):Loading 盒背景进度条的起点,见 loadingBoxProgress。 */
	private static double walkStartDist;
	/**
	 * **中继传送**的等待上限（ms）：这条路上玩家要等「bot 先传送到点位（几秒到几十秒，
	 * 取决于它离那儿多远）→ bot 发 /tpahere → 客户端自动同意 → 位置包到达」，
	 * 比直接敲一条 /phome 长得多。45s 是给 bot 长途飞/走过去的余量；超时按没传成处理。
	 */
	private static final long PRE_TRANSIT_RELAY_TIMEOUT_MS = 45_000L;

	/** 发命令那一刻的玩家坐标：超时判「到底有没有发生位移」用（区分「命令没用」与「抓丢了」）。 */
	private static double preTransitFromX, preTransitFromY, preTransitFromZ;
	/** 本趟前传实际用的等待上限（中继要等得久，见 PRE_TRANSIT_RELAY_TIMEOUT_MS）。 */
	private static long preTransitTimeoutMs = PRE_TRANSIT_TIMEOUT_MS;
	/** 中继请求在途（HTTP 未回）：这期间既不算「传成功」也不算「传失败」。 */
	private static boolean preTransitRelayInFlight = false;
	/** 当前中继请求的接受门 token；迟到的旧 HTTP 回调不得布防新一趟流程。 */
	private static long preTransitRelayToken;
	/** 前传命令还没发出去（等遮罩黑透再发，见 planPreTransit / tickPreTransit）。 */
	private static boolean preTransitPending = false;
	private static final PreTransitRetries preTransitRetries = new PreTransitRetries(3);
	private static cn.oleda.find.town.TownTransitPlanner.Candidate pendingTransitPoint;
	private static cn.oleda.find.town.TownTransitPlanner.Candidate landedTransitPoint;
	private static final java.util.Set<String> enclosedTransitPoints = new java.util.HashSet<>();
	private static TransitEnclosure enclosureProbe;
	private static long enclosureFromLong;
	private static boolean enclosureInconclusive;
	/** 空中重新选点：当前位置自身点不能作为结果，必须落到一个真实传送候选。 */
	private static boolean forceAirborneTransit;
	/**
	 * 前传压黑时长（ms）：按下传送 → 黑色遮罩渐显到**不透明** → 才发传送命令。
	 * 与起飞快黑（TAKEOFF_BLACKOUT_MS=400）同一个套路，只是这里玩家看得见这段渐显
	 * （起飞那次黑完就点火，快慢无所谓），所以给得比 400 稍长一点，观感是「黑下来」而不是「啪一下」。
	 */
	private static final long PRE_TRANSIT_BLACKOUT_MS = TakeoffMask.ENTRY_BLACKOUT_MS;
	/**
	 * 等遮罩黑透的上限（ms）。要比压黑本身长不少：点位飞行是从**点位选择界面**下的单，
	 * 那页还要播完退场动画才把屏幕交给遮罩（见 PhigrosSelectScreen.render 收尾），
	 * 而压黑的时钟从「点击」那一刻就在走 —— 上屏时往往已经黑透了，这里主要是兜底。
	 * 遮罩开关全关时直接不等（见 isEnabled），绝不能因为遮罩出问题把整趟飞行卡死。
	 */
	/** TAKEOFF_SCAN 等区块加载的上限(ms):传送落地后先等落脚区块就绪再扫起飞点。 */
	private static final long CHUNK_WAIT_MS = 15_000L;
	/**
	 * 增量起飞点扫描会话（2026-10-22）：每 tick 只吃 {@link #SCAN_SLICE_MS} 毫秒，
	 * 取代「单帧最多 600ms 的 BFS」——那个正是「选点后进入飞行那一瞬间卡住」的元凶。
	 */
	private static TakeoffScan.Session takeoffScanSession;
	private static final long SCAN_SLICE_MS = 4L;
	/** 起飞点扫描的空手重试窗口(ms):跨维度/首次到访传送后区块对象可能已在但数据没到
	 *  (hasChunk 为真、方块读成空气)—— 空手先别中止,给这段窗口重试。 */
	private static final long SCAN_GIVE_UP_MS = 6_000L;
	/**
	 * 扫描还在推进时的绝对上限(ms,2026-12-20,第 7 条的配套)。6 秒窗口是给「扫完了还没找到」的等待用的;
	 * 扫描本身每帧只有 4ms,扫完 96 格半径要十几秒,到 6 秒就掐的话「节点上限提到 6 万」是空话。
	 */
	private static final long SCAN_HARD_LIMIT_MS = 45_000L;
	/** PATH_TO_TAKEOFF 容错(〇.9.15):Baritone 空闲重发寻路的次数/时刻与进度追踪。
	 *  进水后 Baritone 执行层反复 UNREACHABLE(游泳起伏触发 MovementAscend 的
	 *  playerFeet().y<src.y 判定)而放弃,不能一空闲就中止,给它重试机会。 */
	private static int pathRetryCount;
	private static long lastPathRetryAt;
	private static double pathLastDist = -1;
	private static long pathProgressAt;
	/**
	 * 走不到起飞点就换下一个点(2026-12-20 主人同意):Baritone 连续放弃不再中止整趟,把该点记进
	 * {@link #alignRejected} 后从当前位置重扫;最多换 {@link #PATH_SPOT_SWITCH_MAX} 次。
	 */
	private static final int PATH_SPOT_SWITCH_MAX = 3;
	/** 所有起飞点加起来的寻路时长上限(ms):每个点各自仍有 120s,再加一道合计的,免得一路换下去没完。 */
	private static final long PATH_TOTAL_TIMEOUT_MS = 240_000L;
	private static int pathSpotSwitches;
	private static long pathFirstAt;
	/** 本次寻路的开始时刻与起点距离(日志和「正在预载起飞点」小进度条用)。 */
	private static long pathStartedAt;
	private static double pathStartDist;
	/** 本趟走过「寻路至起飞点」:小进度条只在走过时显示,寻路结束后停在满格。 */
	private static boolean takeoffPathShown;
	/** 起飞步行开了无限落差(2026-12-20 主人:「开启男中音的无限落差寻路」):离开这一段必须还原。 */
	private static boolean takeoffUnlimitedFall;
	private static long lastTakeoffGlideAt;
	/** 扫描空手后下一次重扫的时刻(只在半径内还有区块没加载时才重扫)和「空手原因已记日志」标记。 */
	private static long takeoffRescanAt;
	private static boolean takeoffScanReported;

	/** 起飞压黑时长(ms):对准完成即快速压黑,黑透才点火。 */
	private static final long TAKEOFF_BLACKOUT_MS = 400;
	/** 等全黑的硬超时(ms):低帧率下宁可略有穿帮也不卡住起飞。 */
	private static final long BLACKOUT_WAIT_TIMEOUT_MS = 900;
	/** 正常收敛只要零点几秒;这么久没有更接近中心,说明这个起飞点靠推力到不了。 */
	private static final long ALIGN_STALL_MS = 1_500L;
	/** 对准失败后最多换几次起飞点,用尽才中止。 */
	private static final int ALIGN_MAX_RETRIES = 2;
	/** 起跳速度(原版 0.42):起飞点比起始高一格时,纯水平推力只会把玩家顶在方块侧面。 */
	private static final double ALIGN_HOP_VELOCITY = 0.42;

	/** 每帧入口(主线程,OledaFind END_CLIENT_TICK 调用)。 */
	public static void tick(Minecraft mc) {
		// 中断键
		KeyMapping abort = FindKeyMappings.LOCAL_FLIGHT_ABORT;
		if (abort != null && abort.consumeClick() && state != State.IDLE) {
			abort(mc, "玩家手动中断");
			return;
		}
		if (state != State.IDLE && BaritoneCoexistence.externalPathing()) {
			forceAbort(mc, "检测到其他 Baritone 开始控制玩家，已让出移动控制权");
			return;
		}
		updateFlightTelemetry(mc);
		// 〇.9.24:运镜导演每 tick 推进(内部空转保护,IDLE/DONE/HOLD 下无操作)
		FlightCameraDirector.tick();
		// ⚠ 遮罩兜底(用户口径 2026-09-26):飞行全程必须盖着遮罩,绝不能让玩家看见自己怎么飞的。
		// 旧版是纯事件驱动(下面注释写着「这里不逐帧判」)——只要有一处外部代码把 screen 关掉
		// (地图 mixin 的 setScreen(null)、别的 mod 抢屏…),遮罩就再也回不来。
		// ⚠⚠ 但**玩家自己关的不算**(空格+E → manuallyDismissed):退出永远优先于「保证遮罩在场」。
		// 回补走 restoreScreen() —— 复用**同一个遮罩实例**,相位一个不丢,盖回来就是原来的黑度;
		// 用 show() 新建实例会从透明重新淡入,那就是「传送每次都闪屏」的根(2026-09-26)。
		if (maskRequired(state) && !TakeoffMask.isVisible()) {
			TakeoffMask.restoreScreen();
		}
		// 纯遮罩模式:起飞**整段**(点火 + 爬升到巡航高度)留在全黑里,跑完才揭开。
		// 用户口径 2026-09-26「起飞阶段也在黑色遮罩内完成」—— 所以判据是 isPreTakeoff()
		// 变假的那一刻(控制器脱离 ASCEND / 转入「走过去」),不是点火那一刻。
		if (TakeoffMask.pureMaskMode() && !takeoffRevealed
				&& (state == State.FLY || state == State.WALK_TO_TARGET)
				&& !isPreTakeoff()) {
			takeoffRevealed = true;
			TakeoffMask.requestDim();
		}
		// 〇.9.18:遮罩全程覆盖(对准→点火→巡航→降落),落地才淡出(〇.9.14 只盖起飞)。
		// 离开飞行流程且已落地/流程死掉时交给各事件点显式 requestHide,这里不逐帧判。
		String warehouseMsg = pendingWarehouseMsg;
		if (warehouseMsg != null) {
			pendingWarehouseMsg = null;
			if (ChatFeedback.shouldShow(commandFeedback, ChatFeedback.Level.PROGRESS)) {
				say(mc, "§7[本地飞行] " + warehouseMsg);
			}
		}
		// Commands and point confirmations share the same preparation barrier. The render
		// thread must have submitted one fully black frame before any walking/scanning.
		if (preparationPending && (state == State.DISMOUNT || state == State.GEAR_CHECK || state == State.PRE_TRANSIT)) {
			if (TakeoffMask.isEnabled() && !TakeoffMask.isOpaque()) return;
			// 2026-12-20(主人:「我让你自动关闭灵魂出窍是让你在下单自动飞行后进入飞行流程前自动关闭灵魂出窍」「要在黑幕
			// 完全不透明后自动关闭灵魂出窍」):只在这一个时机关 —— 黑幕已经全不透明、飞行流程还没开始。Tweakeroo 自由视角
			// 开着时输入被换成空输入、鼠标转的不是人,起飞必然失败;黑了之后再关,镜头弹回玩家身上也看不见。
			// 已知的都关掉了才放行(关不掉的最多等 5 秒,见 FreeCamGuard);别的时候一律不关。
			if (!cn.oleda.find.compat.FreeCamGuard.releaseAutomaticFlight()) return;
			preparationPending = false;
			stateEnterAt = System.currentTimeMillis();
			if (state == State.GEAR_CHECK && divertToWalkIfClose(mc)) return;
		}
		switch (state) {
			case IDLE -> { }
			case DISMOUNT -> tickDismount(mc);
			case PRE_TRANSIT -> tickPreTransit(mc);
			case WALK_TO_TARGET -> tickWalkToTarget(mc);
			case GEAR_CHECK -> tickGearCheck(mc);
			case TAKEOFF_SCAN -> tickTakeoffScan(mc);
			case PATH_TO_TAKEOFF -> tickPathToTakeoff(mc);
			case ALIGN -> tickAlign(mc);
			case CINE_ASCENT -> tickCineAscent(mc);
			case FLY -> tickFly(mc);
			case CINE_ARRIVAL -> tickCineArrival(mc);
			case CINE_OUT -> tickCineOut(mc);
			case EMERGENCY_GLIDE -> tickEmergencyGlide(mc);
			case RESTOCK -> {
				if (supply != null && !supply.tick()) {
					if (supply.isFinished()) {
						if (ChatFeedback.shouldShow(commandFeedback, ChatFeedback.Level.COMPLETION)) {
							say(mc, "§a[本地飞行] 补给完成: " + supply.message());
						}
						if (controller != null) {
							try {
								controller.forceCleanup(mc.player);
							} catch (RuntimeException ignored) {
							}
							controller.finishInterruptedProbe("RESTOCK");
							controller = null;
						}
						// ⚠ 这里以前是**手抄一份 reset() 的字段清单**,后来给 reset() 加了字段却没同步,
						// 于是复飞带着上一段的 ETA / 寻路重试计数直接进 GEAR_CHECK;更要命的是漏了
						// TakeoffMask.hide() —— 上一段的遮罩实例已经淡出关屏但还挂在 live 上,
						// 每 tick 兜底把它设回屏幕、它的 render 又立刻关掉自己(mc.gui.screen() 每 tick 开关一次)。
						// 现在统一走 clearFlightState(),不再有第二份清单。
						TakeoffMask.hide();       // 上一段的遮罩作废(已淡出;顺带清 live / HUD 覆盖值)
						clearFlightState();       // 复飞是新的一趟,所有分段状态清零
						preparationPending = true;
						cn.oleda.find.compat.FreeCamGuard.forgetAsked(); // 新的一趟:上一趟没等到结果的「请它关」作废(见 tick 的准备闸)
						TakeoffMask.beginFlight();
						TakeoffMask.show();       // 并从复飞一开始就重新盖住
						enter(State.GEAR_CHECK);
					} else {
						abort(mc, "补给失败: " + supply.message());
					}
					supply = null;
				}
			}
			case ARRIVED -> reset(mc);
			case ABORTED -> tickAborted(mc);
		}
	}

	// ── 启动/停止 ──────────────────────────────────────────────────────────

	/** 「没有指定 y」哨兵：目标 y 由控制器在降落时解析(表面)。int 全域都可能是有意义的高度
	 *  (深板岩洞穴 y 可以为负)，所以不能用「y≤0」当缺省。 */
	public static final int NO_Y = Integer.MIN_VALUE;

	/** 纯遮罩模式:起飞段(点火+爬升)的黑幕是否已经揭开(一次飞行只揭一次,见 tick)。 */
	private static boolean takeoffRevealed;
	/** 本趟是否由点位选择界面发起(waypoint 来源)——决定全屏进度条/GTA 的选择策略。 */
	private static boolean waypointFlight;
	/** 本趟是否由玩家输入的纯指令发起；仅这类来源保留普通完成提示。 */
	private static boolean commandFeedback;

	/** 点位飞行是否强制全屏进度条(点位来源 + 设置开)。遮罩与运镜的判断都问这里。 */
	public static boolean waypointFullscreenForced() {
		if (!waypointFlight) return false;
		var cfg = OledaFind.config();
		return cfg == null || cfg.waypointFlightFullscreen;
	}

	/** FastArrivalClient 分流入口:开始本地飞行。返回 false=未启动(已带提示)。 */
	public static synchronized boolean start(Minecraft mc, int x, int y, int z) {
		return start(mc, x, y, z, false, null);
	}

	/**
	 * @param y       目标 y；{@link #NO_Y} = 无指定 y(降落时解析目标柱顶面)。
	 *                指定 y 时控制器走「反向 OBFS 扫描 → 最近可达落点 → 落地后步行到目标」。
	 * @param waypoint 是否点位选择界面发起（waypoint 来源）。
	 */
	public static synchronized boolean start(Minecraft mc, int x, int y, int z, boolean waypoint) {
		return start(mc, x, y, z, waypoint, null);
	}

	/**
	 * @param targetDimension 目标所在维度（id 或短名；null/空白 = 与玩家当前维度相同）。
	 *        跨维度时本地飞行没有跨维度能力，但小镇在目标维度通常有点位 ——
	 *        PRE_TRANSIT 会先传送过去（见 planPreTransit 的 crossDim 分支）。
	 */
	public static synchronized boolean start(Minecraft mc, int x, int y, int z, boolean waypoint,
	                                         String targetDimension) {
		return start(mc, x, y, z, waypoint, targetDimension, false);
	}

	public static synchronized boolean start(Minecraft mc, int x, int y, int z, boolean waypoint,
	                                         String targetDimension, boolean commandInitiated) {
		if (!cn.oleda.find.onboarding.ClientAccess.ready()) return false;
		boolean airborneRetarget = state != State.IDLE;
		if (airborneRetarget) {
			if (!canRetargetFromAir(mc)) {
				say(mc, "§c[本地飞行] 已有飞行任务进行中,先按中断键");
				return false;
			}
			String blocker = airborneTransitBlocker(mc, x, y, z, targetDimension);
			if (blocker != null) {
				say(mc, "§c[本地飞行] 空中重新选点失败: " + blocker + ",原飞行继续");
				return false;
			}
			FlightTimeline.finish("RETARGET: 玩家在飞行中选择新点位");
			try {
				if (controller != null) {
					controller.forceCleanup(mc.player);
					controller.dumpBlackBox("RETARGET");
				}
			} catch (RuntimeException ignored) {
			}
			if (controller != null) controller.finishInterruptedProbe("RETARGET");
			controller = null;
			supply = null;
			releaseTakeoffInput(mc);
			BaritoneLocal.cancel();
			FlightCameraDirector.reset();
			TakeoffChunkPin.clear();
			clearFlightState();
			cn.oleda.find.compat.TweakerooFakeSneakGuard.restoreIfDisabledByUs();
			ElytraSwap.reset();
			cn.oleda.find.town.TownCommandWatcher.disarm();
			abortGlideActive = false;
			FlightTimeline.begin("空中重新选点");
		} else {
			// 下单那一刻起表(遮罩也是这一刻开始渐显)——全流程分段计时的起点
			FlightTimeline.begin("下单/点位比对");
		}
		if (mc.player == null || mc.level == null) return false;
		if (BaritoneCoexistence.externalPathing()) {
			say(mc, "§c[本地飞行] 检测到其他 Baritone 正在控制玩家，请先停止它再起飞");
			return false;
		}
		preTransitRetries.clear();
		enclosedTransitPoints.clear();
		pendingTransitPoint = null;
		landedTransitPoint = null;
		clearEnclosureProbe();
		gearCheck = new GearCheck();
		// 无指定 y(快速到达订单默认 2D)时先占位,运行期由控制器解析目标柱顶面;
		// 指定 y(点位登记 / xtp 自带)时为目标柱的精确高度。
		int resolvedY = y != NO_Y ? y : mc.level.getMaxY() / 2;
		target = new BlockPos(x, resolvedY, z);
		specifiedY = y != NO_Y ? y : null;
		waypointFlight = waypoint;
		commandFeedback = commandInitiated;
		String wantDim = targetDimension == null ? "" : targetDimension.trim().toLowerCase(java.util.Locale.ROOT);
		if (wantDim.startsWith("minecraft:")) wantDim = wantDim.substring("minecraft:".length());
		LocalFlightManager.targetDimension = wantDim.isEmpty() ? null : wantDim;
		System.out.println("[Oleda][flight] 本地飞行启动: source="
				+ (waypoint ? "waypoint" : "map/command")
				+ " target=(" + x + "," + z + ") specifiedY=" + (y == NO_Y ? "none" : y)
				+ " dim=" + (wantDim.isEmpty() ? "current" : wantDim));
		forceAirborneTransit = airborneRetarget;
		flightStartDist = -1;
		flightRemainingM = -1;
		flightEtaSmooth = -1;
		flightSpeedMps = 0;
		pathRetryCount = 0;
		lastPathRetryAt = 0;
		pathLastDist = -1;
		pathProgressAt = 0;
		pathSpotSwitches = 0;
		pathFirstAt = 0;
		pathStartedAt = 0;
		pathStartDist = 0;
		takeoffPathShown = false;
		lastTakeoffGlideAt = 0;
		takeoffRescanAt = 0;
		takeoffScanReported = false;
		photoArmed = false;
		photoArmedAt = 0;
		photoDone = false;
		takeoffScanSession = null;
		blackoutArmed = false;
		arrivalBlackArmedAt = 0;
		takeoffAnchorFeet = null;
		cineRevealStarted = false;
		approachBlacked = false;
		cn.oleda.find.FastArrivalHud.resetSilky();
		preparationPending = true;
		cn.oleda.find.compat.FreeCamGuard.forgetAsked(); // 新的一趟:上一趟没等到结果的「请它关」作废(见 tick 的准备闸)
		cn.oleda.find.localflight.TakeoffMask.beginFlight(); // 新的一趟:清掉上一趟「玩家手动关罩」的置位
		cn.oleda.find.localflight.TakeoffMask.clearFreeze();
		// 黑色遮罩从「下单一瞬间」开始渐显(用户口径 2026-09-23):装备检查 / 走到起飞点的
		// 寻路过程整个藏进遮罩后面 —— 旧版要到 ALIGN(寻路完成)才 show,玩家全程看着自己
		// Lite 没有点位选择界面:命令行 / 地图 / 按键路径下单,现在就接管画面。
		// 命令行下的单带上 commandInitiated:这里顶掉聊天栏时,替原版丢掉那条已发送命令的草稿
		// (见 TakeoffMask 带参数的 show)。
		cn.oleda.find.localflight.TakeoffMask.show(commandInitiated);
		lastDismountPacketAt = 0;
		if (mc.player.isPassenger()) {
			requestDismount(mc);
			enter(State.DISMOUNT);
			return true;
		}
		return continueStartAfterDismount(mc);
	}

	private static void tickDismount(Minecraft mc) {
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null) {
			reset(mc);
			return;
		}
		long now = System.currentTimeMillis();
		switch (DismountPolicy.decision(player.isPassenger(), now, stateEnterAt)) {
			case CONTINUE -> {
				releaseDismountShift(mc);
				continueStartAfterDismount(mc);
			}
			case TIMEOUT -> {
				releaseDismountShift(mc);
				abort(mc, "无法通过 Shift 离开载具");
			}
			case WAITING -> {
				if (DismountPolicy.shouldRequestShift(now, lastDismountPacketAt)) requestDismount(mc);
			}
		}
	}

	private static void requestDismount(Minecraft mc) {
		if (mc.options.keyShift.isDown()) return;
		mc.options.keyShift.setDown(true);
		dismountShiftPressed = true;
		lastDismountPacketAt = System.currentTimeMillis();
	}

	private static void releaseDismountShift(Minecraft mc) {
		if (!dismountShiftPressed) return;
		if (mc != null) mc.options.keyShift.setDown(false);
		dismountShiftPressed = false;
	}

	private static boolean continueStartAfterDismount(Minecraft mc) {
		// 飞行前点位比对(2026-09-24):目标够远时先传送到最近的可用点(bot 快速三维移动
		// 「最开始那脚传送」同款) —— 命中就停在 PRE_TRANSIT 等落点,跳完继续走装备检查。
		if (planPreTransit(mc)) return state == State.PRE_TRANSIT;
		if (forceAirborneTransit) {
			abort(mc, "飞行中重新选点未找到可用的真实传送点");
			return true;
		}
		// 不传送这条路上也要看距离(用户口径 2026-09-26「如果小于一定距离那直接走过去更省时间」):
		// 目标本来就在跟前时,飞一次的固定开销(爬满 650 + 降下来 ≈ 7.4s)比走过去还贵。
		// 判据与「传送落地后」那条完全一样,就是下面这个 helper —— 任何来源的点位都适用。
		enter(State.GEAR_CHECK);
		return true;
	}

	private static String airborneTransitBlocker(Minecraft mc, int x, int y, int z,
	                                             String targetDimension) {
		if (mc == null || mc.player == null || mc.level == null) return "玩家或世界未就绪";
		var cfg = OledaFind.config();
		if (cfg == null || !cfg.townPreTeleport) {
			return "需要开启「飞行前先传送到最近点位」";
		}
		String currentDim = cn.oleda.find.town.TownCommandWatcher.dimOf(mc.level);
		String wantDim = targetDimension == null ? currentDim
				: targetDimension.trim().toLowerCase(java.util.Locale.ROOT);
		if (wantDim.startsWith("minecraft:")) wantDim = wantDim.substring("minecraft:".length());
		boolean crossDim = !wantDim.equals(currentDim);
		double targetY = y != NO_Y ? y : Double.NaN;
		double tx = x + 0.5;
		double tz = z + 0.5;
		double direct = Double.isNaN(targetY)
				? Math.hypot(tx - mc.player.getX(), tz - mc.player.getZ())
				: Math.sqrt(Math.pow(tx - mc.player.getX(), 2)
						+ Math.pow(tz - mc.player.getZ(), 2)
						+ Math.pow(targetY - mc.player.getY(), 2));
		var candidates = cn.oleda.find.town.TownTransitPlanner.candidatesFromState(
				mc.player.getX(), mc.player.getZ(), tx, tz, targetY).stream()
				.filter(point -> !enclosedTransitPoints.contains(point.command())).toList();
		var plan = cn.oleda.find.town.TownTransitPlanner.planAirborne(
				candidates, cn.oleda.find.town.TownPoints.bots(),
				tx, tz, targetY, crossDim ? wantDim : currentDim, direct, crossDim);
		return plan.teleport() == null
				? (crossDim ? "目标维度没有可用传送点" : "没有可用的真实传送点")
				: null;
	}

	/**
	 * 点位比对并(可选)发传送命令。返回 true = 已进入 PRE_TRANSIT 等落地(或已因飞不了而中止)。
	 *
	 * <p>两种模式:
	 * <ul>
	 *   <li><b>同维度</b>:目标够远(≥1500)时,在「自己的 home / 小镇 phome·ts」里选严格更近的最近点先跳一脚;</li>
	 *   <li><b>跨维度</b>(2026-09-24 用户口径):玩家不在目标维度时本地飞行跨不过去,但小镇在目标
	 *       维度通常有点位 —— 按「离目标最近」选一个该维度的点,**必须传送**;一个都没有就中止并提示。</li>
	 * </ul>
	 */
	private static boolean planPreTransit(Minecraft mc) {
		var cfg = OledaFind.config();
		LocalPlayer p = mc.player;
		if (cfg == null || p == null || target == null) return false;
		String dim = cn.oleda.find.town.TownCommandWatcher.dimOf(mc.level);
		boolean crossDim = targetDimension != null && !targetDimension.equals(dim);
		if (crossDim && !cfg.townPreTeleport) {
			// 跨维度全靠这一脚传送;开关关着就不能硬飞(会在当前维度按目标的 x/z 落地)
			abort(mc, "目标是其它维度(" + targetDimension + ")的坐标,需要开启「飞行前先传送到最近点位」才能跨过去");
			return true;
		}
		if (!cfg.townPreTeleport) {
			if (forceAirborneTransit) {
				abort(mc, "飞行中重新选点需要开启「飞行前先传送到最近点位」");
				return true;
			}
			return false;
		}
		// 目标 y:点位自带 / xtp 指定的那个;没有就用占位 y(该点位不会用 y 算落差)
		double targetY = specifiedY != null ? specifiedY : Double.NaN;
		double tx = target.getX() + 0.5, tz = target.getZ() + 0.5;
		// 直达基线也用**三维**(与候选的 toTarget 同口径,「省了多少」才可比)
		double direct = Double.isNaN(targetY)
				? Math.hypot(tx - p.getX(), tz - p.getZ())
				: Math.sqrt(Math.pow(tx - p.getX(), 2) + Math.pow(tz - p.getZ(), 2)
						+ Math.pow(targetY - p.getY(), 2));
		var candidates = preTransitRetries.remaining(cn.oleda.find.town.TownTransitPlanner.candidatesFromState(
				p.getX(), p.getZ(), tx, tz, targetY)).stream()
				.filter(point -> !enclosedTransitPoints.contains(point.command())).toList();
		var plan = forceAirborneTransit
				? cn.oleda.find.town.TownTransitPlanner.planAirborne(
						candidates, cn.oleda.find.town.TownPoints.bots(),
						tx, tz, targetY, crossDim ? targetDimension : dim, direct, crossDim)
				: cn.oleda.find.town.TownTransitPlanner.plan(
						candidates, cn.oleda.find.town.TownPoints.bots(),
						tx, tz, targetY, crossDim ? targetDimension : dim, direct, crossDim,
						!enclosedTransitPoints.isEmpty());
		String botInfo = plan.nearestBotDist() < Double.MAX_VALUE
				? " 最近空闲bot=" + plan.nearestBotLabel()
						+ String.format(java.util.Locale.ROOT, " %.0f格", plan.nearestBotDist())
				: "";
		// 「我要看到数据」:每次比对都把候选排行打进日志(含落差的三维距离) ——
		// 下次再怀疑「明明有更近的点没选」,直接看这行就知道是没扫到、还是被门槛挡了。
		System.out.println("[Oleda][flight] 点位比对: 直飞 " + Math.round(direct) + " 格"
				+ " → " + (plan.teleport() != null ? "选 " + plan.teleport().label() : "不传送")
				+ " | 候选(离目标,前5,维度=" + cn.oleda.find.town.TownTransitPlanner
						.normalizeDim(crossDim ? targetDimension : dim) + "): "
				+ rankText(candidates, crossDim ? targetDimension : dim, direct, crossDim, plan.teleport())
				+ botInfo
				+ (cn.oleda.find.town.TownPoints.deadTeleports().isEmpty() ? ""
						: " | 本场已拉黑: " + cn.oleda.find.town.TownPoints.deadTeleports()));
		if (plan.teleport() == null) {
			if (forceAirborneTransit) {
				abort(mc, "飞行中重新选点没有可用的真实传送点");
				return true;
			}
			if (crossDim) {
				// 跨维度且一个可用点位都没有:本地飞行飞不过去,别硬起飞
				abort(mc, "目标在其它维度(" + targetDimension + "),但没有该维度的传送点 "
						+ "(先在那边用一次 /phome 或 /ts 让 mod 记住,或在设置里填好「我的小镇」)");
				return true;
			}
			FlightController.dbg("[前传] 点位比对:不传送(直达 " + Math.round(direct) + " 格)" + botInfo);
			return false;
		}
		var c = plan.teleport();
		FlightController.dbg("[前传] 点位比对:" + (crossDim ? "跨维度→" : "直飞 " + Math.round(direct) + " 格 →")
				+ "先传送 " + c.label() + String.format(java.util.Locale.ROOT, "(离目标 %.0f 格)", c.toTarget())
				+ " 命令=/" + c.command());
		// 先把遮罩压到全黑再发传送命令（用户口径 2026-09-26：按下传送 → 黑透 → 再传送+寻路）。
		// 命令不在这里发，延迟到 tickPreTransit 里（见 sendPreTransitCommand）——
		// 那时画面已经全黑，传送那一瞬间玩家绝对看不见。
		preTransitLabel = c.label();
		preTransitCommand = c.command();
		pendingTransitPoint = c;
		landedTransitPoint = null;
		clearEnclosureProbe();
		preTransitTimeoutMs = PRE_TRANSIT_TIMEOUT_MS;
		preTransitRelayInFlight = false;
		preTransitPending = true;
		cn.oleda.find.town.TownCommandWatcher.disarm();
		// 压黑(用户口径 2026-09-26:点击传送 → 黑色遮罩渐显至不透明 → 才执行传送+寻路)。
		// 走的就是老版本起飞那一套 requestTakeoffBlackout —— 平时那层只是 PEAK_ALPHA=0.62 的
		// 半透明压暗(底图要可见),只有压黑才把峰值拉到 1.0 = 真全黑,所以等的是它。
		// 命令**不在这里发**,延迟到 tickPreTransit 里(见 sendPreTransitCommand)——那时画面已全黑。
		TakeoffMask.requestTakeoffBlackout(PRE_TRANSIT_BLACKOUT_MS);
		enter(State.PRE_TRANSIT);
		statusLine = "中转传送中";
		return true;
	}

	/**
	 * 真正把前传命令发出去（或发起中继）。从 {@link #tickPreTransit} 里、
	 * 遮罩黑透之后调用 —— 落点抓取的起点也是在这里取的，取的是**传送前**的位置。
	 */
	private static void sendPreTransitCommand(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) {
			finishPreTransit(mc);
			return;
		}
		preTransitFromX = p.getX();
		preTransitFromY = p.getY();
		preTransitFromZ = p.getZ();
		cn.oleda.find.town.TownCommandWatcher.disarm();
		// ── 中继候选（relay:<pointKey>）：别组的 phome 玩家自己敲不动，请服务端派那一组的
		//    bot 去敲，再由它 /tpahere 把玩家拉过去（用户口径的「接力传送」）。──
		if (preTransitCommand.startsWith(cn.oleda.find.town.TownTransitPlanner.RELAY_PREFIX)) {
			String pointKey = preTransitCommand.substring(
					cn.oleda.find.town.TownTransitPlanner.RELAY_PREFIX.length());
			preTransitTimeoutMs = PRE_TRANSIT_RELAY_TIMEOUT_MS;
			preTransitRelayInFlight = true;
			// 先布防缓存窗口：bot 可能在 HTTP 回调前就把 /tpahere 邀请推到聊天栏。
			long relayToken = cn.oleda.find.FastArrivalClient.beginRelayAccept(PRE_TRANSIT_RELAY_TIMEOUT_MS);
			preTransitRelayToken = relayToken;
			boolean rosterArmed = cn.oleda.find.FastArrivalClient.armRelayAcceptAny(
					relayToken, relayBotUsernames(), PRE_TRANSIT_RELAY_TIMEOUT_MS);
			statusLine = "中继传送中…";
			FlightController.dbg("[前传] 中继: 请服务端派 " + preTransitLabel + " 组的 bot 去 " + pointKey);
			String relayDimension = targetDimension != null ? targetDimension
					: cn.oleda.find.town.TownCommandWatcher.dimOf(mc.level);
			cn.oleda.find.town.TownApi.relay(pointKey, target.getX() + .5, target.getZ() + .5, relayDimension, result -> {
				if (relayToken != preTransitRelayToken || state != State.PRE_TRANSIT) return;
				preTransitRelayInFlight = false;
				if (result.ok()) {
					// 把 bot 的游戏内用户名喂给自动同意门（用户名的来源是云端快照，不是应答）
					String username = botUsernameOf(result.botId());
					statusLine = "中继传送中… 等 /tpahere";
					// 重新计时：bot 到位前的这段不算在玩家的等待里
					stateEnterAt = System.currentTimeMillis();
					if (!rosterArmed && !cn.oleda.find.FastArrivalClient.armRelayAccept(
							relayToken, username, PRE_TRANSIT_RELAY_TIMEOUT_MS)) return;
					// ⚠ 回调是异步的(HTTP 往返后回主线程):这期间玩家可能已经按了中断、
					// 或者命令早超时走掉了。不判 state 的话会把状态行**无条件改回**中继文案,
					// 而后续的 statusLine 都是 += 追加 → 变成「中继传送中… 等 /tpahere | 寻路至起飞点 | 飞行中」
					// 这种粘住不走的鬼东西(2026-09-26 评审)。
					if (state != State.PRE_TRANSIT) return;
				} else {
					cn.oleda.find.FastArrivalClient.cancelRelayAccept();
					say(mc, "§c[本地飞行] 中继未完成: " + result.text());
					if (retryPreTransit(mc, result.confirmedRejection())) return;
					finishPreTransit(mc);
				}
			});
			return;
		}
		cn.oleda.find.FastArrivalClient.beginTransitChatFilter(PRE_TRANSIT_TIMEOUT_MS);
		p.connection.sendCommand(preTransitCommand); // 走原版命令链;mixin 顺手布防落点抓取
		statusLine = "中转传送中";
	}

	/** Replan only after a confirmed failure; HTTP timeouts may already have dispatched a bot. */
	private static boolean retryPreTransit(Minecraft mc, boolean confirmed) {
		preTransitRelayToken = 0L;
		cn.oleda.find.FastArrivalClient.cancelRelayAccept();
		cn.oleda.find.town.TownCommandWatcher.disarm();
		if (!preTransitRetries.failed(preTransitCommand, confirmed)) return false;
		System.out.println("[Oleda][flight] 中转候选失败,重新选择次近可用点(已排除 "
				+ preTransitRetries.failures() + " 个)");
		return planPreTransit(mc);
	}

	/** botId → 游戏内用户名（云端快照下发里有；拿不到就返回空串=不武装自动同意）。 */
	private static String botUsernameOf(String botId) {
		if (botId == null || botId.isBlank()) return "";
		for (var b : cn.oleda.find.town.TownPoints.bots()) {
			if (botId.equals(b.id())) return b.name() == null ? "" : b.name();
		}
		return "";
	}

	private static java.util.List<String> relayBotUsernames() {
		return cn.oleda.find.town.TownPoints.bots().stream()
				.filter(cn.oleda.find.town.TownPoints.BotInfo::online)
				.map(cn.oleda.find.town.TownPoints.BotInfo::name)
				.filter(name -> name != null && name.toLowerCase(java.util.Locale.ROOT)
						.startsWith("olelank"))
				.distinct()
				.toList();
	}

	/**
	 * 同维度候选按「离目标」排序取前几个,给日志看（未扫描到/被门槛挡了一眼可查）。
	 * 每条后面标注它会被哪一条门槛拦下 —— {@code ←选} 是这次选中的、{@code 省得少} 是
	 * 不满足 MIN_SAVING、{@code 传不动} 是本场拉黑的。没有标注 = 本来该选它却被跳过了(那就是 bug)。
	 */
	private static String rankText(java.util.List<cn.oleda.find.town.TownTransitPlanner.Candidate> cs,
	                               String wantDim, double direct, boolean crossDim,
	                               cn.oleda.find.town.TownTransitPlanner.Candidate chosen) {
		String want = cn.oleda.find.town.TownTransitPlanner.normalizeDim(wantDim);
		var list = new java.util.ArrayList<cn.oleda.find.town.TownTransitPlanner.Candidate>();
		for (var c : cs) {
			if (cn.oleda.find.town.TownTransitPlanner.normalizeDim(c.dimension()).equals(want)) list.add(c);
		}
		if (list.isEmpty()) return "(无)";
		list.sort(java.util.Comparator.comparingDouble(
				cn.oleda.find.town.TownTransitPlanner.Candidate::toTarget));
		// 与 plan() 同一套门槛：直达 <1500 时要求省得更多（短途的绝对值小，要盖住传送本身的成本）
		double need = direct < cn.oleda.find.town.TownTransitPlanner.MIN_DIRECT_DIST
				? cn.oleda.find.town.TownTransitPlanner.MIN_SAVING_SHORT
				: cn.oleda.find.town.TownTransitPlanner.MIN_SAVING;
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < Math.min(5, list.size()); i++) {
			var c = list.get(i);
			if (i > 0) sb.append(" | ");
			sb.append(c.label()).append(String.format(java.util.Locale.ROOT, " %.0f格", c.toTarget()));
			if (chosen != null && c.command().equals(chosen.command())) {
				sb.append(" ←选");
			} else if (cn.oleda.find.town.TownPoints.isTeleportDead(c.command())) {
				sb.append("(传不动)");
			} else if (!crossDim && direct - c.toTarget() < need) {
				sb.append("(省得少)");
			}
		}
		if (list.size() > 5) sb.append(" …共 ").append(list.size()).append(" 个");
		return sb.toString();
	}

	/** PRE_TRANSIT:等传送落地(位置包/跳变都会让 Watcher 置位),超时放行走正常流程。 */
	private static void tickPreTransit(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) {
			enter(State.GEAR_CHECK);
			return;
		}
		// 命令还压着没发：等遮罩**真·不透明**(不是相位值,是「相位 × 峰值」后的实际黑度)。
		// 2026-09-26 关键修正:判据不能再加 `TakeoffMask.isVisible()` 这个前提 ——
		// 点位飞行是从点位选择界面下的单,那一刻遮罩还没上屏(那页要播完退场),isVisible 为假,
		// 于是等待被整个跳过、命令在黑幕起来之前就发出去了,玩家全程看着自己怎么被传送 = 闪屏。
		// 现在压黑请求在点击那一刻就记下了(见 TakeoffMask 的 pendingBlackout),遮罩一上屏就是黑的。
		if (preTransitPending) {
			if (TakeoffMask.isEnabled() && !TakeoffMask.isOpaque()) {
				return;
			}
			preTransitPending = false;
			stateEnterAt = System.currentTimeMillis(); // 传送超时从「命令发出」那一刻起算
			sendPreTransitCommand(mc);
			return;
		}
		if (cn.oleda.find.town.TownCommandWatcher.teleported()) {
			// 跨维度必须**校验实际落点维度**:命令打偏/维度串不符时,绝不能就这么起飞
			// —— 否则会在错误的维度按目标的 x/z 飞过去落地(2026-09-24 盘点抓出的漏洞)。
			String nowDim = cn.oleda.find.town.TownCommandWatcher.dimOf(mc.level);
			if (targetDimension != null && !targetDimension.equals(nowDim)) {
				// 落点的实际维度和档案里记的不符 = 这个点位对跨维度不可用（档案过期/记错）。
				// 同样进会话黑名单，免得同一次游戏里反复选中它、反复中止。
				cn.oleda.find.town.TownPoints.markTeleportDead(preTransitCommand);
				if (retryPreTransit(mc, true)) return;
				abort(mc, "传送落在 " + nowDim + " 维度,不是目标维度 " + targetDimension + ",已中止");
				return;
			}
			System.out.println("[Oleda][flight] 已传送至 " + preTransitLabel + ",继续飞行流程");
			landedTransitPoint = pendingTransitPoint;
			finishPreTransit(mc);
			return;
		}
		if (preTransitRelayInFlight) {
			return; // 中继请求还在路上（HTTP 往返），别当成「没传成」
		}
		// 中继路上保活落点抓取:布防只有 12s TTL,而中继要等 bot 长途赶来(上限 45s);
		// 玩家自己敲 /tpaccept 的那条路更没有「同意」钩子。不补这一下就永远抓不到落地,
		// 只能干等满 45s 超时还打一行「传送未生效」。
		if (preTransitCommand.startsWith(cn.oleda.find.town.TownTransitPlanner.RELAY_PREFIX)
				&& !cn.oleda.find.town.TownCommandWatcher.teleported()) {
			cn.oleda.find.town.TownCommandWatcher.armRelayIfIdle();
		}
		if (System.currentTimeMillis() - stateEnterAt > preTransitTimeoutMs) {
			// 「命令发出去了却没发生位移」才算这个点位传不动（名字被改 / 没权限 / 插件不认），
			// 记进**会话黑名单**，本场后续比对不再选它（否则每次下单都白等 5s）。
			// ⚠ 必须用「玩家真动没动」判，不能用「布防有没有抓到」判：档案过期时（/sethome 换过家、
			// 点位被改）真实落点会和档案差很远，位移可能不到抓取阈值 16 格 → 抓不到但传送其实生效了，
			// 按「没抓到」去拉黑会把一个好点位冤枉掉。这里用 64 格做分界（真传送至少几百格）。
			double moved = Math.hypot(p.getX() - preTransitFromX,
					Math.hypot(p.getY() - preTransitFromY, p.getZ() - preTransitFromZ));
			if (moved < 64.0) {
				cn.oleda.find.town.TownPoints.markTeleportDead(preTransitCommand);
			} else {
				System.out.println("[Oleda][flight] 传送生效了但没抓到落点(落点与档案差得多?),本条不拉黑");
			}
			String nowDim = cn.oleda.find.town.TownCommandWatcher.dimOf(mc.level);
			if (targetDimension != null && !targetDimension.equals(nowDim)) {
				// 跨维度传送没生效:玩家还在原维度,继续飞只会在错维度落地 —— 中止并说实话
				abort(mc, "传送未生效(仍在" + nowDim + "维度),已中止跨维度飞行");
				return;
			}
			if (forceAirborneTransit) {
				abort(mc, "飞行中重新选点的传送未生效,已安全中止");
				return;
			}
			System.out.println("[Oleda][flight] 传送未生效,直接继续飞行流程");
			finishPreTransit(mc);
		}
	}

	private static void finishPreTransit(Minecraft mc) {
		pendingTransitPoint = null;
		// Every callback, including relay rejection/timeouts, must pass the landing dimension gate.
		String actualDimension = mc.level == null ? null : cn.oleda.find.town.TownCommandWatcher.dimOf(mc.level);
		if (mc.level == null || (targetDimension != null && !targetDimension.equals(actualDimension))) {
			abort(mc, "中转未到达目标维度(" + targetDimension + "),已中止本地飞行");
			return;
		}
		forceAirborneTransit = false;
		cn.oleda.find.town.TownCommandWatcher.disarm();
		preTransitLabel = "";
		preTransitCommand = "";
		preTransitTimeoutMs = PRE_TRANSIT_TIMEOUT_MS;
		preTransitRelayInFlight = false;
		preTransitRelayToken = 0L;
		cn.oleda.find.FastArrivalClient.cancelRelayAccept();
		preTransitPending = false;
		// 传送落地后**不动黑度,保持全黑**。
		//  · 纯遮罩模式:后面还有装备检查 / 寻路 / 对准 / 点火 / 爬升,用户口径是「起飞阶段也在
		//    黑色遮罩内完成」,所以这一段必须继续全黑,由 tick() 的 takeoffRevealed 在脱离 ASCEND
		//    时才揭开。
		//  · 运镜模式:后面归 tickAlign 的对准压黑管,再由 tickCineAscent 的 requestUnopaque
		//    把黑幕交给定格照片。这里若先退成 0.62,而运镜模式**不画壁纸**(wallpaperPath=false),
		//    世界会直接透出来 —— 用户口径 2026-09-26「点位界面下单 + GTA 动画,黑遮罩丢失」。
		// (上一版这里无条件 requestDim,是那条回归的根。)
		// 传送会瞬移一大段：进度条必须按**落地后**的位置重新起算，否则传送那一下进度会猛跳一截、
		// 看着很割裂(用户口径 2026-09-26)。不传送/传送没生效时重置也无害，只是重新取一次起点。
		flightStartDist = -1;
		flightRemainingM = -1;
		flightEtaSmooth = -1;
		// 落点离目标已经很近时不再起飞 —— 直接走过去(用户口径 2026-09-26)。
		if (landedTransitPoint != null && landedTransitPoint.walkOnly()) {
			LocalPlayer p = mc.player;
			if (p != null && cn.oleda.find.town.TownTransitPlanner.withinWalkingTransitRange(
					p.getX(), p.getZ(), target.getX() + 0.5, target.getZ() + 0.5)) {
				beginTransitWalk(mc);
			} else {
				enclosedTransitPoints.add(landedTransitPoint.command());
				if (!planPreTransit(mc)) abort(mc, "步行点的实际落点偏离目标，未找到其它中转点");
			}
			return;
		}
		if (divertToWalkIfClose(mc)) return;
		enter(State.GEAR_CHECK);
	}

	/**
	 * 落到目标 30 格内就不再起飞、直接走过去;返回 true = 已转入步行。
	 *
	 * <p>用户口径 2026-09-26:「**任何方式**的传送后均走 30 格阈值走路」。
	 * 所以这个判定有三道,最后一道是**结构性的**:
	 * <ol>
	 *   <li>{@link #start} 里 —— 压根不传送时,目标本来就在跟前;</li>
	 *   <li>{@link #finishPreTransit} 里 —— 传送落地(直连 / 中继 / 跨维度 / 没传成走超时)之后;</li>
	 *   <li>{@link #tickGearCheck} 里 —— **兜底**:装备检查是所有非步行路径的必经入口,
	 *       不管将来再加什么传送方式,只要玩家是被送到目标附近的,到这一步都会被拦下来走路。</li>
	 * </ol>
	 * 步行同样是盖着遮罩走的({@code maskRequired(WALK_TO_TARGET)} 为真),所以不额外暴露画面。
	 */
	private static boolean divertToWalkIfClose(Minecraft mc) {
		if (!nearTargetForWalk(mc)) return false;
		beginTransitWalk(mc);
		return true;
	}

	private static void beginTransitWalk(Minecraft mc) {
		enter(State.WALK_TO_TARGET);
		walkRetryGate.reset();
		walkTarget = walkGoal(mc);
		walkStartDist = WalkProgress.start(mc.player == null ? 0 : walkDistance(mc.player, walkTarget));
		walkRetryGate.start();
		walkProgressWatchdog.reset();
		statusLine = "正在等待寻路环境就绪";
		System.out.println("[Oleda][flight] [步行] 等待 Baritone 世界与区块就绪 目标=" + walkTarget
				+ " 指定Y=" + (specifiedY == null ? "无" : specifiedY));
	}

	/** 无 Y 订单在近距离步行时也必须解析目标地表,不能把世界高度占位值交给 Baritone。 */
	private static BlockPos walkGoal(Minecraft mc) {
		int surface = target.getY();
		if (specifiedY == null && mc.level != null) {
			surface = mc.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
					target.getX(), target.getZ());
		}
		return new BlockPos(target.getX(), WalkTargetMath.referenceY(specifiedY, surface), target.getZ());
	}

	private static double walkDistance(LocalPlayer player, BlockPos goal) {
		return Math.sqrt(player.distanceToSqr(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5));
	}

	/** 落点水平距离是否已近到「不用飞、走过去就行」。垂直落差交给 Baritone 自己走。 */
	private static boolean nearTargetForWalk(Minecraft mc) {
		LocalPlayer p = mc == null ? null : mc.player;
		if (p == null || target == null) return false;
		return Math.hypot(target.getX() + 0.5 - p.getX(), target.getZ() + 0.5 - p.getZ()) < WALK_INSTEAD_DIST;
	}

	/**
	 * 这些状态下遮罩**必须**盖着(传送 / 寻路 / 起飞 / 巡航 / 降落全程)。
	 * CINE_OUT(淡出中)、RESTOCK(补给,可能要让玩家看见)、ARRIVED/ABORTED/IDLE 不在此列。
	 */
	/** 遮罩此刻是否该盖着（供 TakeoffMask 的原版强制界面拦截判断）。 */
	public static boolean maskShouldBeUp() {
		return maskRequired(state);
	}

	/**
	 * 飞行中主手是否归控制器所有（烟花 / 三叉戟）：冻结 Q（丢弃）、换快捷栏、换手、拾取方块。
	 *
	 * <p>用户口径 2026-09-26：「在飞行中需要强制锁定主手握持物（烟花或者三叉戟），屏蔽玩家的 q
	 * （丢弃动作）和任何切换主手物品动作」。
	 *
	 * <p>遮罩在场时这些本来就按了没反应（遮罩吞掉所有按键，滚轮也只在没有界面时才换快捷栏），
	 * 所以真正要堵的是**遮罩不在场的那些窗口**：空格+E 退出遮罩之后、每 tick 兜底回补之间那一拍、
	 * 以及遮罩功能关着的时候。判据因此挂在**飞行状态**上而不是「遮罩在不在」。
	 *
	 * <p>RESTOCK 不锁：那一段要玩家自己聊天、按起飞键；ARRIVED/ABORTED/IDLE 飞行已结束。
	 *
	 * <p>只吞**输入**，不动背包 —— mod 自己换主手走的是 `Inventory.setSelectedSlot` /
	 * SWAP 背包点击（服务器记账那套），不经过输入层，所以不需要任何放行开关。
	 */
	public static boolean mainHandLocked() {
		return switch (state) {
			case DISMOUNT, PRE_TRANSIT, WALK_TO_TARGET, GEAR_CHECK, TAKEOFF_SCAN, PATH_TO_TAKEOFF,
					ALIGN, CINE_ASCENT, FLY, EMERGENCY_GLIDE, CINE_ARRIVAL, CINE_OUT -> true;
			default -> false;
		};
	}

	private static boolean maskRequired(State s) {
		return switch (s) {
			case DISMOUNT, PRE_TRANSIT, WALK_TO_TARGET, GEAR_CHECK, TAKEOFF_SCAN, PATH_TO_TAKEOFF,
					ALIGN, CINE_ASCENT, FLY, EMERGENCY_GLIDE, CINE_ARRIVAL -> true;
			default -> false;
		};
	}

	/**
	 * 「走过去」状态(2026-09-26 用户口径):传送落点离目标很近时不点火、不开鞘翅，
	 * 黑遮罩全程盖着让 Baritone 走到目标，然后复用 CINE_OUT/ARRIVED 的收尾。
	 *
	 * <p>发路径由**就绪状态**驱动，而不是固定延时：Baritone 世界和脚下 3×3 区块未就绪时
	 * 一个请求都不发；就绪后的下一 tick 立刻发。之后仅在 Baritone 已空闲且环境仍就绪时
	 * 最多重发 2 次，因此不会形成每 tick 热循环。
	 */
	private static void tickWalkToTarget(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) {
			reset(mc);
			return;
		}
		long now = System.currentTimeMillis();
		if (walkTarget == null) walkTarget = walkGoal(mc);
		double horizontal = Math.hypot(walkTarget.getX() + 0.5 - p.getX(), walkTarget.getZ() + 0.5 - p.getZ());
		boolean alreadyArrived = p.blockPosition().closerThan(walkTarget, (int) WALK_ARRIVE_RADIUS + 1);
		if (WalkArrivalPolicy.shouldFinishNormally(alreadyArrived, specifiedY != null, false, false, horizontal)) {
			finishWalkNormally(mc);
			return;
		}
		if (now - stateEnterAt > WALK_TO_TARGET_TIMEOUT_MS) {
			if (WalkArrivalPolicy.shouldFinishNormally(false, specifiedY != null, false, true, horizontal)) {
				finishWalkNormally(mc);
			} else {
				BaritoneLocal.cancel();
				abort(mc, "走到目标超时");
			}
			return;
		}
		double remaining = walkDistance(p, walkTarget);
		boolean pathActive = BaritoneLocal.isPathing();
		if (pathActive) walkProgressWatchdog.record(remaining, now);
		boolean stalled = pathActive && walkProgressWatchdog.stalled(now);
		if (pathActive && !stalled) return;
		if (stalled) {
			BaritoneLocal.cancel();
			System.out.println("[Oleda][flight] [步行] 路径持续活动但无进展,取消并重试 目标=" + walkTarget);
		}
		boolean environmentReady = BaritoneLocal.isWorldReadyForPath(mc, p.blockPosition());
		WalkRetryGate.Decision dispatch = walkRetryGate.next(pathActive && !stalled, environmentReady);
		if (dispatch == WalkRetryGate.Decision.ACTIVE) return;
		if (dispatch == WalkRetryGate.Decision.WAIT) {
			statusLine = "正在等待寻路环境就绪";
			return;
		}
		if (dispatch == WalkRetryGate.Decision.EXHAUSTED) {
			if (WalkArrivalPolicy.shouldFinishNormally(false, specifiedY != null, true, false, horizontal)) {
				finishWalkNormally(mc);
			} else {
				BaritoneLocal.cancel();
				abort(mc, "目标点不可达(步行寻路连续 " + WALK_REPATH_MAX + " 次重试仍无结果)");
			}
			return;
		}
		walkProgressWatchdog.start(remaining, now);
		statusLine = "正在步行至目标";
		if (dispatch == WalkRetryGate.Decision.INITIAL) {
			System.out.println("[Oleda][flight] [步行] 环境就绪,开始近距离寻路 目标=" + walkTarget
					+ " 剩余=" + Math.round(remaining));
		} else {
			System.out.println("[Oleda][flight] [步行] 环境就绪,重发寻路(第 " + walkRetryGate.retries() + "/"
					+ WALK_REPATH_MAX + " 次) 目标=" + walkTarget + " 剩余=" + Math.round(remaining));
		}
		BaritoneLocal.pathToNear(walkTarget, (int) WALK_ARRIVE_RADIUS);
	}

	private static void finishWalkNormally(Minecraft mc) {
		BaritoneLocal.cancel();
		FlightTimeline.finish("ARRIVED 已到达目标(步行)");
		if (ChatFeedback.shouldShow(commandFeedback, ChatFeedback.Level.COMPLETION)) {
			say(mc, "§a[本地飞行] 已到达目标");
		}
		TakeoffMask.requestHide();
		enter(State.CINE_OUT);
	}

	private static void enter(State s) {
		// 离开「寻路至起飞点」一律关掉起飞步行的无限落差窗口:到达 / 换点 / 中止各自已经关过,这里是兜底 ——
		// 以后再有新的出路漏了关,也不会让无限落差留到别的步行段(摔伤是红线)
		if (s != State.PATH_TO_TAKEOFF) endTakeoffWalk();
		if (FlightController.DEBUG && s != state) {
			FlightController.dbg("[状态] " + state + " → " + s);
		}
		// 全流程分段计时:起飞前这几段在这里打点;FLY(上升/巡航/逼近/下降/步行)由控制器相位打点。
		// 同时给起飞前每一段写上**人话状态**(用户口径 2026-09-26:「你自行要写正在扫描/正在寻路」)——
		// 纯遮罩模式下这一段只有一块全黑,右下角那簇就靠这行字告诉玩家现在在干嘛。
		// PRE_TRANSIT 的具体点位文案更准,由 planPreTransit / sendPreTransitCommand 覆盖。
		switch (s) {
			case DISMOUNT -> { FlightTimeline.mark("Shift脱离载具"); statusLine = "正在离开载具"; }
			case PRE_TRANSIT -> { FlightTimeline.mark("前传(传送+等落地)"); statusLine = "正在传送至点位"; }
			case WALK_TO_TARGET -> { FlightTimeline.mark("走到目标(近距离不飞)"); statusLine = "正在步行至目标"; }
			case GEAR_CHECK -> { FlightTimeline.mark("装备检查"); statusLine = "正在进行自检"; }
			case TAKEOFF_SCAN -> { FlightTimeline.mark("起飞点扫描"); statusLine = "正在扫描环境"; }
			case PATH_TO_TAKEOFF -> { FlightTimeline.mark("走到起飞点"); statusLine = "正在预载起飞点"; }
			case ALIGN -> {
				FlightTimeline.mark("对准");
				statusLine = "正在校准";
				alignBestDist = Double.MAX_VALUE;
				alignProgressAt = System.currentTimeMillis();
			}
			case CINE_ASCENT, FLY -> { FlightTimeline.mark("起飞+上升"); statusLine = "正在起飞"; }
			case CINE_ARRIVAL, CINE_OUT, ARRIVED -> FlightTimeline.mark("到达收尾");
			default -> { }
		}
		state = s;
		stateEnterAt = System.currentTimeMillis();
		// 〇.9.24:进检查/空闲/中止即归还镜头(单点兜底,abort/reset/重飞全覆盖)
		if (s == State.GEAR_CHECK || s == State.IDLE || s == State.ABORTED) FlightCameraDirector.reset();
		// 〇.9.14:进入起飞对准流程即启用黑遮罩(仅 ESC=开菜单 / 空格+E=强制退出可交互)
		if (s == State.ALIGN) TakeoffMask.show();
		// 起飞收尾(把黑幕从全黑放回压暗档、揭开壁纸与进度条)**不在这里**:
		// 用户口径 2026-09-26「起飞阶段也在黑色遮罩内完成」—— 点火与整段爬升都要留在全黑里,
		// 爬完(控制器脱离 ASCEND)才算起飞完成。那一拍由 tick() 每帧判定,见 takeoffRevealed。
	}

	/**
	 * 是否处于「起飞前」那一段(下单 → 传送 → 寻路 → 对准 → **点火 → 爬升到巡航高度**)。
	 *
	 * <p>纯遮罩模式下这一段一律全黑、右下角只留一枚 Loading(用户口径 2026-09-26),
	 * 壁纸与全屏进度条要等起飞**整段跑完**才渐显出来。
	 *
	 * <p>用户口径 2026-09-26 追加:「起飞阶段也在黑色遮罩内完成」—— 所以点火之后的**爬升**
	 * 也算「起飞前」:FLY 里只要控制器还停在 {@code ASCEND} 就仍然是黑屏,
	 * 脱离 ASCEND(进巡航/逼近/下降)那一刻才揭开。
	 */
	public static boolean isPreTakeoff() {
		if (state == State.CINE_ASCENT) return true;
		if (state == State.FLY && controller != null
				&& controller.phase == FlightController.Phase.ASCEND) {
			return true;
		}
		return switch (state) {
			case DISMOUNT, PRE_TRANSIT, GEAR_CHECK, TAKEOFF_SCAN, PATH_TO_TAKEOFF, ALIGN -> true;
			default -> false;
		};
	}

	/** True only while a real in-air local flight can safely be redirected. */
	public static boolean canRetargetFromAir(Minecraft mc) {
		return mc != null && mc.player != null && mc.level != null
				&& FlightMenuAccess.canRetarget(state, mc.player.onGround());
	}

	public static boolean canOpenPointMenu(Minecraft mc) {
		if (mc == null || mc.player == null) return false;
		var screen = mc.gui.screen();
		return FlightMenuAccess.canOpen(state, mc.player.onGround(),
				screen != null, screen instanceof TakeoffMask);
	}

	/** The complete locally controlled takeoff/airborne/landing lease used by compatibility guards. */
	public static boolean isCompatibilityHoldActive() {
		return switch (state) {
			case DISMOUNT, GEAR_CHECK, TAKEOFF_SCAN, PATH_TO_TAKEOFF, ALIGN, CINE_ASCENT,
					FLY, EMERGENCY_GLIDE, RESTOCK, CINE_ARRIVAL, CINE_OUT, ARRIVED -> true;
			default -> false;
		};
	}

	/** Trident sounds are muted from gear check through the landing presentation. */
	public static boolean isFlightSoundSuppressionActive() {
		return isCompatibilityHoldActive();
	}

	/** 起飞输入注入复位:中断/应急时立即还输入给玩家,否则注入的 jump=true 残留导致原地弹跳。 */
	private static void releaseTakeoffInput(Minecraft mc) {
		// 0905:use 键兜底松开——abort 可能发生在巡航踢按住期间(takeoffInputActive 已 false,
		// 走不到下方早退后面的逻辑),模拟按住的 use 键必须无条件释放。
		FlightTelemetry.autoKeyUse(false);
		mc.options.keyUse.setDown(false);
		if (!takeoffInputActive) return;
		takeoffInputActive = false;
		LocalPlayer p = mc.player;
		if (p != null) {
			p.input.keyPresses = Input.EMPTY;
			if (p.isUsingItem()) {
				FlightTelemetry.markRelease("takeoff-release");   // 1.3.18 诊断
				p.releaseUsingItem();
			}
		}
	}

	public static void abort(Minecraft mc, String reason) {
		abort(mc, reason, true);
	}

	private static void abort(Minecraft mc, String reason, boolean announce) {
		releaseDismountShift(mc);
		forceAirborneTransit = false;
		preTransitRelayToken = 0L;
		cn.oleda.find.FastArrivalClient.cancelRelayAccept();
		// 空中失败统一受控缓降(bot safeElytraStop 原则:绝不高空收翼、绝不自由落体)。
		// ABORTED 态由 tickAborted 继续驱动 safeStopTick 直到落地。
		LocalPlayer p = mc.player;
		if (p != null && !p.onGround()) abortGlideActive = true;
		if (takeoffSpot != null) BaritoneLocal.cancel();
		// 指定 y 落地的「步行至目标」也走 Baritone:中断时必须一并取消，否则它会继续拖着玩家走。
		BaritoneLocal.cancel();
		endTakeoffWalk();   // 起飞步行开着的无限落差窗口一并关掉
		emergencyPlatform = null;
		if (controller != null && p != null) {
			try {
				controller.forceCleanup(p);
			} catch (RuntimeException ignored) {
			}
		}
		if (p != null && p.onGround()) {
			Vec3 v = p.getDeltaMovement();
			p.setDeltaMovement(0, v.y, 0);
		}
		releaseTakeoffInput(mc);
		photoArmed = false;
		photoArmedAt = 0;
		blackoutArmed = false;
		arrivalBlackArmedAt = 0;
		approachBlacked = false;
		TakeoffChunkPin.clear();
		TakeoffMask.clearFreeze();
		TakeoffMask.requestHide();
		cn.oleda.find.town.TownCommandWatcher.disarm();
		// 中止也要有数据:全流程分段总账 + 黑匣子(用户 2026-09-24:要看到数据)
		FlightTimeline.finish("ABORTED: " + reason);
		if (controller != null) {
			controller.dumpBlackBox("ABORT " + reason);
			controller.finishInterruptedProbe("ABORTED " + reason);
		}
		if (announce) say(mc, "§c[本地飞行] 中止: " + reason);
		enter(State.ABORTED);
	}

	/** Explicit player override: end the task now and return movement/camera control immediately. */
	public static void forceAbort(Minecraft mc, String reason) {
		try {
			if (state != State.IDLE && state != State.ABORTED) abort(mc, reason);
		} finally {
			// Ordinary failures keep driving a safe descent. A deliberate force exit
			// relinquishes that control too, while leaving airborne elytra deployed.
			reset(mc);
		}
	}

	/**
	 * Hands movement/camera ownership back before a bot order replaces an in-flight
	 * local route. The normal abort text is suppressed because the caller already
	 * explains the automatic bot fallback; normal player aborts keep their message.
	 */
	public static synchronized void releaseForBotHandoff(Minecraft mc) {
		if (state == State.IDLE) return;
		try {
			if (state != State.ABORTED) abort(mc, "切换为 bot 飞行", false);
		} finally {
			reset(mc);
		}
	}

	/**
	 * 放弃定格捕捉(未拍成/流程转向别处)。
	 * **必须**连同 clearFreeze 一起做:只清 photoArmed 而不管 freezeArmed 的话,
	 * 遮罩会卡在"捕捉窗"状态——render 里 capturing 恒真、整个到达段什么都不画
	 * (黑幕不压、机位硬切全暴露、HUD 也被 hideGui 一直藏着)。
	 */
	private static void abandonFreezeCapture() {
		photoArmed = false;
		photoArmedAt = 0;
		TakeoffMask.clearFreeze();
	}

	/**
	 * 到达切机位前先压黑并等它黑透(机位要从起飞点瞬移到目的地,必须在全黑下切)。
	 * 返回 false=还没黑透,调用方这一拍先别切。900ms 硬超时兜底:宁可略有穿帮也不卡在到达。
	 */
	private static boolean arrivalBlackReady() {
		if (TakeoffMask.isOpaque()) return true;
		long now = System.currentTimeMillis();
		if (arrivalBlackArmedAt == 0) {
			arrivalBlackArmedAt = now;
			return false;
		}
		return now - arrivalBlackArmedAt >= 900L;
	}

	/**
	 * 分段级可变状态的复位。**每一趟飞行的终点都走这里**(reset 收尾、RESTOCK 补给完复飞),
	 * 所以不许再出现第二份手抄清单 —— 上一版 RESTOCK 分支自己抄了一份,后来 reset() 加了字段
	 * 却没同步,复飞就带着上一段的 ETA / 寻路重试计数起飞(2026-09-26 评审抓出)。
	 *
	 * <p>不含「流程收尾」那几件(遮罩放行、Baritone/Tweakeroo/ElytraSwap 还原、enter(IDLE)),
	 * 那些只在整趟结束时做。
	 */
	private static void clearFlightState() {
		clearEnclosureProbe();
		forceAirborneTransit = false;
		preparationPending = false;
		TakeoffMask.clearFreeze(); // 定格纹理 GPU 释放,不跨航班泄漏
		photoArmed = false;
		photoArmedAt = 0;
		photoDone = false; // 复飞是新的一趟,定格必须重拍
		blackoutArmed = false;
		arrivalBlackArmedAt = 0;
		takeoffAnchorFeet = null;
		cineRevealStarted = false;
		approachBlacked = false;
		alignStableTicks = 0;
		alignRejected.clear();
		alignRetryCount = 0;
		alignBestDist = Double.MAX_VALUE;
		alignProgressAt = 0;
		lastJumpLogged = false;
		takeoffInputActive = false;
		flightStartDist = -1;
		flightRemainingM = -1;
		flightEtaSmooth = -1;
		flightSpeedMps = 0;
		pathRetryCount = 0;
		lastPathRetryAt = 0;
		pathLastDist = -1;
		pathProgressAt = 0;
		pathSpotSwitches = 0;
		pathFirstAt = 0;
		pathStartedAt = 0;
		pathStartDist = 0;
		takeoffPathShown = false;
		lastTakeoffGlideAt = 0;
		takeoffRescanAt = 0;
		takeoffScanReported = false;
		equipWaitTicks = 0;
		takeoffRevealed = false;
		walkRetryGate.reset();
		walkProgressWatchdog.reset();
		walkTarget = null;
		walkStartDist = 0;
		// 前传:旧版 reset() 漏清 preTransitPending(只有 finishPreTransit 清)——
		// planPreTransit 每次都会重设,今天不出事,但下一处改动就会踩。
		preTransitLabel = "";
		preTransitCommand = "";
		preTransitTimeoutMs = PRE_TRANSIT_TIMEOUT_MS;
		preTransitRelayInFlight = false;
		preTransitRelayToken = 0L;
		cn.oleda.find.FastArrivalClient.cancelRelayAccept();
		cn.oleda.find.FastArrivalClient.clearTransitChatFilter();
		preTransitPending = false;
		cn.oleda.find.FastArrivalHud.resetSilky();
		preTransitRetries.clear();
	}

	private static void clearEnclosureProbe() {
		enclosureProbe = null;
		enclosureFromLong = 0;
		enclosureInconclusive = false;
	}

	private static void reset(Minecraft mc) {
		releaseDismountShift(mc);
		boolean finishingTask = state != State.IDLE;
		releaseTakeoffInput(mc); // 边缘:ARRIVED 恰好发生在注入窗口内也要还输入
		// 〇.9.18:流程收尾遮罩兜底——若已在淡出(ARRIVED)不重复;否则直接关(IDLE 无飞行画面)
		TakeoffMask.hide();
		clearFlightState();
		TakeoffChunkPin.clear();
		if (controller != null) {
			controller.cancelVisual(mc.player);
			controller.finishInterruptedProbe("RESET");
		}
		controller = null;
		supply = null;
		takeoffSpot = null;
		takeoffScanSession = null;   // 航班结束后别再把扫描会话(待扫队列 + 已访问集)留在内存里
		emergencyPlatform = null;
		specifiedY = null;
		waypointFlight = false;
		commandFeedback = false;
		BaritoneLocal.cancel(); // 指定 y 落地的步行可能还在跑:复位即取消
		BaritoneLocal.setUnlimitedFall(false); // 无限落差只活在步行段内
		takeoffUnlimitedFall = false;   // 起飞步行开的那扇窗口随航班结束一起关
		// 起飞前开着的 Tweakeroo 伪潜行(被守卫关掉的那个)在流程结束时静默还原(用户口径 2026-09-23)
		cn.oleda.find.compat.TweakerooFakeSneakGuard.restoreIfDisabledByUs();
		ElytraSwap.reset(); // 在途的飞行中换翅记账一并清掉
		cn.oleda.find.town.TownCommandWatcher.disarm(); // 在途的小镇传送观察一并清掉
		targetDimension = null;
		abortGlideActive = false;
		enter(State.IDLE);
		// Run after both capture and camera restoration; never override an idle player's F1.
		if (finishingTask) cn.oleda.find.compat.HudHide.set(mc, false);
		statusLine = "";
	}

	/** ABORTED 态:空中时持续受控缓降,落地后才真正复位。 */
	private static void tickAborted(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) {
			reset(mc);
			return;
		}
		if (!abortGlideActive) {
			reset(mc);
			return;
		}
		if (p.onGround() || p.isInWater()) {
			if (p.isFallFlying()) p.stopFallFlying();
			System.out.println("[Oleda][flight] 已安全落地");
			reset(mc);
			return;
		}
		if (controller != null) {
			controller.safeStopTick(p);
		} else {
			// controller 不存在(如寻路阶段中止):不碰滑翔,玩家自己接管
			abortGlideActive = false;
			reset(mc);
		}
	}

	/**
	 * 每帧更新飞行遥测(剩余距离/平滑速度,HUD 与遮罩面板共用)。
	 *
	 * <p>剩余路程 = <b>纯 xz 平面</b>上「到当前航路点的水平距离 + 航路点→目标的水平步行段」。
	 *
	 * <p>⚠ 2026-09-26 用户口径(第三次重申):「这个只看 xz 平面坐标剩余」。
	 * 中途有一版把落差 {@code dy} 也开方进去(当时的理由是「落点比玩家低 61 格,进度上看不见」),
	 * 但巡航高度固定到 650 之后落差动辄四五百格 —— 那点「看不见」的收益被彻底淹没:
	 * 人明明已经飞到目标正上方了,剩余还挂着 500m,进度条也停在半截,看着就是错的。
	 * 落差归落差,进度只认真实水平位移。
	 *
	 * <p>同一段还有一处数学错误一并去掉:旧版算落点航段写的是
	 * {@code sqrt(hypot(水平)² 之外还多套了一层 sqrt)} —— 即 {@code sqrt(hypot + dy²)}
	 * 而不是 {@code sqrt(hypot² + dy²)},量纲都不对。现在整段不需要了。
	 */
	private static void updateFlightTelemetry(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null || target == null || state == State.IDLE) return;
		// 本趟 ETA 系数:本机历史在当前档(服务器 + 模式 + 调参)下的实测值,没有就用兜底。每趟打一行,
		// 日志里能直接对出「这一趟 ETA 是按哪一档算的」。
		etaCoefficients = FlightEtaHistory.coefficients(controller != null ? controller.riptideMode() : modeRiptide);
		long orderAt = FlightTimeline.orderAtMs();
		// 同一趟里档变了(历史在后台刚读完 / 换了档)就再打一行更正,免得日志里只留下「内置兜底」。
		if (orderAt != 0 && (orderAt != etaLoggedFor || !etaCoefficients.equals(etaLogged))) {
			etaLoggedFor = orderAt;
			etaLogged = etaCoefficients;
			System.out.println(String.format(java.util.Locale.ROOT,
					"[Oleda][flight] ETA 校准档: 巡航 %.0f m/s 起飞前 %.1fs 爬升 %.1fs 逼近 %.1fs 降落 %.1fs 落地步行 %.1fs (%s)",
					etaCoefficients.cruiseMps(), etaCoefficients.preFlightS(), etaCoefficients.ascendS(),
					etaCoefficients.approachS(), etaCoefficients.descendS(), etaCoefficients.walkS(),
					etaCoefficients.measured() ? "本机历史 " + etaCoefficients.flights() + " 趟" : "内置兜底"));
		}
		double remaining = Math.hypot(target.getX() + 0.5 - p.getX(), target.getZ() + 0.5 - p.getZ());
		flightRemainingM = remaining;
		if (state == State.PRE_TRANSIT) {
			// 前传(传送+等落地)期间还没「起飞」：起点留空，等落地后再取。
			// 否则传送瞬移会让进度条先涨一截、落地后又跳回 0(用户口径 2026-09-26「很割裂」)。
			flightStartDist = -1;
		} else if (flightStartDist < 0) {
			flightStartDist = Math.max(1, remaining);
		} else if (remaining > flightStartDist) {
			// 落点选定后路程含步行段,可能比起飞时的直线距离还长一点 —— 起点跟着抬,
			// 进度才不会被钳在 0(总长只会抬、不会缩,进度条不回退)。
			flightStartDist = remaining;
		}
		Vec3 v = p.getDeltaMovement();
		double mps = Math.sqrt(v.x * v.x + v.z * v.z) * 20.0;
		flightSpeedMps += (mps - flightSpeedMps) * 0.12;
		// ETA(2026-12-05 重做,主人:「每次飞会一次性提示几十分钟,过一会才会趋于较准确,不直观也不好用」):
		// 旧版 = 剩余距离 ÷ 当前瞬时速度 —— 起飞前 / 爬升段水平速度只有 0~4 m/s,一上来就是几十分钟,
		// 再靠每 tick 2% 的限幅滑好几秒才回到真值。现在按阶段走模型(FlightEtaModel):
		// 起飞前 + 爬升 + 巡航(剩余 ÷ 巡航速度)+ 逼近 + 降落 + 落地步行,各段耗时与巡航速度取
		// 本机历史在同一档调参下的实测值 —— 下单那一刻就接近真值,之后只随距离线性递减;
		// 巡航段再拿本趟均速逐步接替历史值(这趟飞得慢 / 换了调参,几秒内跟上)。
		// 模型不覆盖的状态(应急滑翔 / 收尾动画)才退回「剩余 ÷ 速度」的旧口径;前传(传送)期间两者都不用。
		long now = System.currentTimeMillis();
		FlightEtaModel.Stage stage = etaStage();
		double rawEta = -1;
		if (stage == FlightEtaModel.Stage.WALK) {
			// 步行段用自己的速度口径 —— 平滑速度刚从几百 m/s 掉下来,直接拿它除会把
			// 「还有 30 格要走」算成 1 秒。
			rawEta = remaining / (flightSpeedMps > 1.0 ? Math.min(flightSpeedMps, 4.5) : 4.3);
		} else if (stage != null) {
			FlightController c = controller;
			rawEta = FlightEtaModel.inflightSeconds(etaCoefficients, stage,
					c != null ? (now - c.phaseStartedAt()) / 1000.0 : 0,
					Math.max(0, FlightTimeline.secondsSinceOrder(now)), preFlightFloorS(p),
					remaining, walkAfterLandingM(),
					c != null ? c.cruiseCoveredM(remaining) : -1,
					c != null ? c.cruiseElapsedS(now) : -1);
		} else if (flightSpeedMps > 0.5 && !preFlightState() && state != State.PRE_TRANSIT) {
			// 前传(传送)期间玩家不是自己在赶路,「剩余 ÷ 速度」没有意义:边走边下单会先闪一下几十分钟
			// (2026-12-06 复查补)。这一段不估 —— 全屏进度 HUD 本来就改显状态文字,小面板显示「计算中」。
			rawEta = remaining / flightSpeedMps;
		}
		// 模型本身是连续量,只抹平相位切换处的小台阶;首个样本直接取模型值,不从离谱初值慢慢滑。
		// 步行段 / 没有模型的状态(应急滑翔)原始值跟着速度抖,仍走旧的小幅限变(用户口径 2026-09-26:数字不乱跳)。
		flightEtaSmooth = FlightEtaModel.smooth(flightEtaSmooth, rawEta,
				stage == null || stage == FlightEtaModel.Stage.WALK);
	}

	/**
	 * 当前所处的 ETA 段(见 {@link FlightEtaModel.Stage});null = 模型不覆盖(应急滑翔 / 收尾动画等)。
	 * 飞行中按控制器的相位;起飞前那几个状态算一段;全程步行(目标就在跟前)单独算。
	 */
	private static FlightEtaModel.Stage etaStage() {
		if (state == State.WALK_TO_TARGET) return FlightEtaModel.Stage.WALK;
		FlightController c = controller;
		if (c != null && (state == State.FLY || state == State.CINE_ASCENT || state == State.CINE_ARRIVAL)) {
			return switch (c.phase) {
				case ASCEND -> FlightEtaModel.Stage.ASCEND;
				case CRUISE -> FlightEtaModel.Stage.CRUISE;
				case APPROACH -> FlightEtaModel.Stage.APPROACH;
				case DESCEND -> FlightEtaModel.Stage.DESCEND;
				case WALK_TO_TARGET -> FlightEtaModel.Stage.WALK;
				default -> null;
			};
		}
		return preFlightState() ? FlightEtaModel.Stage.PRE_FLIGHT : null;
	}

	private static boolean preFlightState() {
		return state == State.DISMOUNT || state == State.GEAR_CHECK || state == State.TAKEOFF_SCAN
				|| state == State.PATH_TO_TAKEOFF || state == State.ALIGN;
	}

	/**
	 * 起飞前剩余时间的下限:还要走到起飞点的步行时间 + 对准收尾。起飞点还没定(或已过对准)给 0。
	 * 历史里的「起飞前」是个平均值,寻路远了会低估 —— 有实测距离就用实测的。
	 */
	private static double preFlightFloorS(LocalPlayer p) {
		if (takeoffSpot == null || (state != State.PATH_TO_TAKEOFF && state != State.ALIGN)) return 0;
		double d = Math.hypot(takeoffSpot.getX() + 0.5 - p.getX(), takeoffSpot.getZ() + 0.5 - p.getZ());
		return Math.min(120, d / FlightEtaModel.WALK_MPS + 1.2);
	}

	/** 落点已定时「落点 → 目标」的步行距离;未定给 -1(模型改用历史步行耗时)。 */
	private static double walkAfterLandingM() {
		if (controller == null || target == null || controller.landingSpot() == null) return -1;
		BlockPos spot = controller.landingSpot();
		return Math.hypot(spot.getX() - target.getX(), spot.getZ() - target.getZ());
	}

	/**
	 * 预计剩余时间(秒);&lt;=0 = 算不出(调用方显示「计算中」)。
	 *
	 * <p>值在 {@link #updateFlightTelemetry} 里逐 tick 算好并**平滑**(步行段用自己的速度口径，
	 * 且每 tick 只允许小幅变化)—— 直接在这里现算会让数字随速度抖动乱跳(用户口径 2026-09-26)。
	 */
	public static double flightEtaSeconds() {
		return flightEtaSmooth;
	}

	/** 剩余水平距离(格);未运行返回 -1。 */
	public static double flightRemainingM() {
		return flightRemainingM;
	}

	/** 飞行进度 0..1(按起点距/剩余距);未运行返回 0。 */
	public static double flightProgress() {
		if (flightStartDist <= 0 || flightRemainingM < 0) return 0;
		return Math.max(0, Math.min(1, 1 - flightRemainingM / flightStartDist));
	}

	/** 起点距离(格);进度条逐帧重算用,未运行返回 -1。 */
	public static double flightStartDistM() {
		return flightStartDist;
	}

	/** 平滑水平速度 m/s。 */
	public static double flightSpeedMps() {
		return flightSpeedMps;
	}

	public static boolean isRunning() {
		return state != State.IDLE;
	}

	/** Forwards a server position correction from the network callback to the active flight. */
	public static void noteServerPositionCorrection(long nowMs) {
		FlightController active = controller;
		if (active != null && state == State.FLY) {
			active.noteServerPositionCorrection(nowMs);
		}
	}

	/**
	 * 是否在「前传」(点位传送 / 中继)阶段。
	 *
	 * <p>这段时间还没有飞行进度可言（进度条必然是 0%），HUD 应该改显示 {@link #statusLine()}，
	 * 否则玩家看着一根不动的 0% 条会以为卡死了（用户口径 2026-09-26）。
	 */
	public static boolean isPreTransit() {
		return state == State.PRE_TRANSIT;
	}

	/** 蓄力视觉是否激活中(控制器存在且正在真踢/视觉蓄力)。 */
	public static boolean chargeVisualActive() {
		return controller != null && controller.isChargeVisualActive();
	}

	public static State state() {
		return state;
	}

	public static String statusLine() {
		if (controller != null && controller.phase == FlightController.Phase.ASCEND) {
			return "正在起飞 ASCEND";
		}
		if (controller != null && state == State.FLY) {
			return statusLine + " | " + controller.phase + (controller.message.isBlank() ? "" : " " + controller.message);
		}
		return statusLine;
	}

	public static BlockPos target() {
		return target;
	}

	/** 聊天消息转发(FastArrivalClient.onGameMessage 调用):补给服务监听 tpa/完成提示。 */
	public static void onChatMessage(String text) {
		ChatSupplyService s = supply;
		if (s != null) s.onChatMessage(text);
        if (state == State.PRE_TRANSIT && !preTransitPending && !preTransitRelayInFlight
                && !cn.oleda.find.town.TownCommandWatcher.teleported()
                && DirectTransitRejection.matches(preTransitCommand, text)) {
            Minecraft mc = Minecraft.getInstance();
            cn.oleda.find.town.TownPoints.markTeleportDead(preTransitCommand);
            if (!retryPreTransit(mc, true)) finishPreTransit(mc);
        }
	}

	/**
	 * 中继传送的 {@code /tpaccept} 已经替玩家发出（FastArrivalClient.tryRelayAccept 调）。
	 *
	 * <p>用户口径 2026-09-26「明明已经接受 bot tpahere 了，为什么还显示等 tpahere 中」——
	 * 同意这件事只有 FastArrivalClient 知道，它以前不通知任何人，于是状态行一直卡在
	 * 「等 /tpahere」，要等玩家真落地（旧版甚至要等满 45s 超时）才变。
	 */
	public static void onRelayAccepted(String botName) {
		if (state != State.PRE_TRANSIT) return; // 命令早已收尾(中止/超时)时不当真
		statusLine = "已同意中继传送（" + botName + "），等落地…";
	}

	// ── 状态处理 ───────────────────────────────────────────────────────────

	private static void tickGearCheck(Minecraft mc) {
		// 兜底闸(见 divertToWalkIfClose):装备检查是所有非步行路径的必经入口 ——
		// 任何传送方式把玩家送到目标 30 格内,都在这里转成步行,不再白飞一趟。
		// 放在穿鞘翅之前:走路不需要鞘翅。
		if (divertToWalkIfClose(mc)) return;
		LocalPlayer p = mc.player;
		if (p == null) {
			if (System.currentTimeMillis() - stateEnterAt > 10_000L) reset(mc);
			return;
		}
		double dist = Math.sqrt(p.distanceToSqr(target.getX() + 0.5, target.getY() + 0.5, target.getZ() + 0.5));
		// 2026-12-23:「选择飞行模式」自动/三叉戟/烟花按所选项判定,见 GearCheckMode。
		GearCheck.Result r = gearCheck.check(p, dist,
				OledaFind.config() != null ? OledaFind.config().localFlightMode : 0);
		if (!r.ok) {
			abort(mc, "装备不足: " + String.join("; ", r.problems));
			return;
		}
		// 穿戴鞘翅(服务器记账);开启「无视是否穿戴鞘翅」则完全跳过(玩家自己穿融合甲等)
		if (!OledaFind.config().localSkipElytraEquip) {
			// 第一拍发一次 QUICK_MOVE,之后每拍**只回验**服务端有没有把鞘翅记进胸甲槽。
			// ⚠ 点击绝不能每拍重发 —— 旧版发完就走、不等回验;上一版改成「等服务端」,
			// 却把点击也每拍重发了一遍,服务端于是每拍收到一次 QUICK_MOVE,胸甲被反复换进换出,
			// 还会在第 10 拍误报「鞘翅换装失败」中止一趟其实已经装好的飞行(2026-09-26 评审抓出)。
			if (equipWaitTicks == 0 && ensureElytraWorn(mc, p, r.elytraSlot) >= 0) {
				equipWaitTicks = 1;
				return; // 停在 GEAR_CHECK,下一 tick 起只回验
			}
			if (equipWaitTicks > 0) {
				if (!GearCheck.isWorthyElytra(
						p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST))) {
					if (++equipWaitTicks > 10) {
						abort(mc, "鞘翅换装失败(QUICK_MOVE 未生效,胸甲不是可用的鞘翅)");
						return;
					}
					return;
				}
				equipWaitTicks = 0; // 服务端已记账,放行
			}
		}
		if ("riptide".equals(r.mode)) {
			// 三叉戟提前换到主手(SWAP 记账;ignite 时 FlightController 会再校验主手)
			swapToHotbar(mc, p, r.tridentSlot);
		} else {
			lastFireworkNeeded = r.fireworkNeeded;
		}
		modeRiptide = "riptide".equals(r.mode);
		lastModeFirework = !modeRiptide;
		statusLine = (modeRiptide ? "激流模式" : "烟花模式");
		// 判定证据进日志(2026-09-24 用户口径:要看到数据)——「为什么走了烟花」有据可查
		System.out.println("[Oleda][flight] 装备判定: 模式=" + statusLine + " | " + r.note
				+ (r.problems.isEmpty() ? "" : " | 问题=" + String.join("; ", r.problems)));
		enter(State.TAKEOFF_SCAN);
	}

	private static void tickTakeoffScan(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) {
			if (System.currentTimeMillis() - stateEnterAt > 10_000L) reset(mc);
			return;
		}
		BlockPos feet = p.blockPosition();
		long now = System.currentTimeMillis();
		// ① 区块就绪门(2026-09-24 实测):飞行前传送到新地点后立刻扫描时,落脚区块还没加载,
		//    客户端把未加载方块一律读成空气 → 扫描必然空手 →「找不到起飞点」当场中止,
		//    传送白跑还把玩家扔在半路(日志实证:18:49:59 / 18:50:15 连续两次)。
		//    未就绪就等着(状态行可见),最多 CHUNK_WAIT_MS;超时再按老逻辑扫一次并如实报错。
		if (!chunksReady(mc, feet) && now - stateEnterAt < CHUNK_WAIT_MS) {
			statusLine = "正在扫描环境[Loading]";
			return;
		}
		// ② 增量扫描（2026-10-22）：每 tick 4ms 预算，绝不单帧卡 600ms。
		if (TakeoffScan.clearanceAtCurrent(mc.level, feet) && !alignRejected.contains(feet.asLong())) {
			takeoffScanSession = null;
			takeoffSpot = feet;
			// 2026-12-20(主人同意,只进日志):选了哪个点、为什么是它,事后有据可查
			System.out.println("[Oleda][flight] 起飞点选定 来源=原地(脚下就够净空) spot=" + feet.toShortString());
			enter(State.ALIGN);
			return;
		}
		// 增量扫描：同一趟扫描拆到多帧，每帧只吃 SCAN_SLICE_MS。
		// 起点变了（玩家走开 / 传送落地）就重开会话。
		long fromLong = feet.asLong();
		if (takeoffScanSession == null || takeoffScanSession.fromLong() != fromLong) {
			takeoffScanSession = new TakeoffScan.Session(feet, alignRejected);
			takeoffRescanAt = 0;
			takeoffScanReported = false;
		}
		if (enclosureFromLong != fromLong) clearEnclosureProbe();
		TakeoffScan.Spot spot = takeoffScanSession.step(mc.level, now + SCAN_SLICE_MS);
		if (spot != null && spot.clearanceOk) {
			// 2026-12-20(主人同意,只进日志):选了哪个点、离起点多远多高、几步、代价多少
			int scanned = takeoffScanSession.nodes();
			System.out.println("[Oleda][flight] 起飞点选定 来源=扫描 spot=" + spot.pos.toShortString()
					+ " 相对起点 dx=" + (spot.pos.getX() - feet.getX()) + " dy=" + (spot.pos.getY() - feet.getY())
					+ " dz=" + (spot.pos.getZ() - feet.getZ()) + " 步数=" + spot.steps
					+ " 代价=" + String.format(java.util.Locale.ROOT, "%.1f", spot.cost)
					+ " 已扫格数=" + scanned + " 扫描用时=" + (now - stateEnterAt) + "ms"
					+ " 已排除=" + alignRejected.size());
			takeoffScanSession = null;
			takeoffSpot = spot.pos;
			if (!BaritoneLocal.pathTo(takeoffSpot)) {
				abort(mc, "Baritone 寻路不可用");
				return;
			}
			beginTakeoffPath(mc, p, now);
			enter(State.PATH_TO_TAKEOFF);
			return;
		}
		// Run the shell probe in parallel with the takeoff search. Resetting the
		// takeoff session must not reset the shell probe, or every retry discards
		// all progress and the probe can never finish.
		if (tickEnclosureProbe(mc, p, feet)) return;
		if (spot == null) {
			if (!takeoffScanSession.done) {
				statusLine = "正在扫描环境";
				return;             // 本帧预算用完，下一 tick 继续
			}
			logTakeoffScanEmpty(mc, feet);
			spot = takeoffScanSession.result;
		}
		// 没有净空 OK 的点：重试窗口内先等一等(刚传送落地时区块数据可能还没到),窗口走完再按下面处理。
		if (now - stateEnterAt < SCAN_GIVE_UP_MS) {
			statusLine = "正在扫描环境[Retry]";
			// 2026-12-20(主人同意):扫完一遍没找到,就不再每帧从头重扫。旧写法把剩下的窗口全花在重复同一次扫描上,
			// 既挤占中转点封闭检测的时间,又得不到新结果;现在只有半径内还有区块没加载完,才隔一秒重扫一遍。
			if (now >= takeoffRescanAt && !radiusChunksLoaded(mc.level, feet)) {
				takeoffRescanAt = now + 1000L;
				takeoffScanSession = null;
			}
			return;
		}
		// 2026-12-20:扫描还在推进(没扫完、也没到节点上限)时不被 6 秒窗口打断 —— 每帧只给 4ms,扫完 96 格半径
		// 要十几秒,到点就掐的话「节点上限提到 6 万」是空话。扫完、或到 SCAN_HARD_LIMIT_MS 兜底,再走下面的中止逻辑。
		if (!takeoffScanSession.done && now - stateEnterAt < SCAN_HARD_LIMIT_MS) {
			statusLine = "正在扫描环境";
			return;
		}
		logTakeoffScanEmpty(mc, feet);
		// A home that has remained at the landing point with loaded chunks and no
		// reachable open-sky takeoff spot is unusable for transit. This is broader
		// than the geometric shell proof: a door, an unknown chunk, or a failed
		// alignment still leaves the home impossible to launch from. Persist the
		// blacklist and replan instead of silently aborting the whole order.
		boolean landedHome = landedTransitPoint != null && "home".equals(kindOf(landedTransitPoint));
		if (shouldMarkHomeUnusable(landedHome, p.onGround(), chunksReady(mc, feet),
				now - stateEnterAt, SCAN_GIVE_UP_MS)) {
			String reason = alignRejected.isEmpty() ? "无可用起飞点" : "起飞点到不了";
			System.out.println("[Oleda][transit] home 自动列入黑名单(" + reason + "): "
					+ landedTransitPoint.label() + " feet=" + feet.toShortString()
					+ " nodes=" + (takeoffScanSession == null ? 0 : takeoffScanSession.nodes())
					+ " rejected=" + alignRejected.size()
					+ " enclosure=" + (enclosureInconclusive ? "INCONCLUSIVE" : "PENDING/NONE"));
			handleBlockedTransit(mc, p, true);
			return;
		}
		if (!alignRejected.isEmpty()) {
			abort(mc, "找不到可抵达的起飞点(最近的 " + alignRejected.size() + " 个起飞点到不了(对准或寻路失败),其余没有净空)");
			return;
		}
		abort(mc, "找不到起飞点(需要可站立地面+净空的露天位置;已扫描 "
				+ (now - stateEnterAt + 999) / 1000 + "s)");
	}

	/**
	 * 扫描半径内的区块是不是都加载完了(2026-12-20)。扫完一遍没找到起飞点时用它决定值不值得再扫:
	 * 没加载的区块在扫描里是墙,等它加载完再扫一遍才可能有新结果。
	 */
	private static boolean radiusChunksLoaded(net.minecraft.world.level.Level level, BlockPos from) {
		int r = TakeoffScan.RADIUS + 1;
		int minCx = (from.getX() - r) >> 4, maxCx = (from.getX() + r) >> 4;
		int minCz = (from.getZ() - r) >> 4, maxCz = (from.getZ() + r) >> 4;
		for (int cx = minCx; cx <= maxCx; cx++) {
			for (int cz = minCz; cz <= maxCz; cz++) {
				if (!level.hasChunk(cx, cz)) return false;
			}
		}
		return true;
	}

	/**
	 * 起飞点扫描空手的原因(2026-12-20 主人同意,只进日志不动界面):查不出「为什么找不到」是旧中止信息的缺口。
	 * 每次扫描只报一次;窗口到期时还在扫的,由中止前那一次补报。
	 */
	private static void logTakeoffScanEmpty(Minecraft mc, BlockPos feet) {
		TakeoffScan.Session session = takeoffScanSession;
		if (session == null || takeoffScanReported) return;
		takeoffScanReported = true;
		String reason = switch (session.stop()) {
			case EXHAUSTED -> "扫完(走得到的范围里没有能站且头顶通透的格子)";
			case NODE_CAP -> "到节点上限(" + TakeoffScan.NODE_CAP + " 格)";
			case NO_WORLD -> "世界不可用";
			default -> "窗口到期时还在扫";
		};
		System.out.println("[Oleda][flight] 起飞点扫描未找到 起点=" + feet.toShortString()
				+ " 已扫格数=" + session.nodes() + " 停止原因=" + reason
				+ " 半径内区块全部加载=" + radiusChunksLoaded(mc.level, feet)
				+ " 已排除=" + alignRejected.size()
				+ " 用时=" + (System.currentTimeMillis() - stateEnterAt) + "ms");
	}

	/**
	 * 进入「寻路至起飞点」(2026-12-20):记下起点距离(日志和预载进度条用);胸甲是能展开的鞘翅才给
	 * Baritone 开无限落差(主人:「开启男中音的无限落差寻路」)—— 没有鞘翅兜底时落差保持默认 3 格。
	 */
	private static void beginTakeoffPath(Minecraft mc, LocalPlayer p, long now) {
		if (pathFirstAt == 0) pathFirstAt = now;
		pathStartedAt = now;
		pathLastDist = -1;
		pathRetryCount = 0;
		lastPathRetryAt = 0;
		takeoffPathShown = true;
		pathStartDist = Math.max(1.0, pathDistance(p, takeoffSpot));
		boolean canGlide = TakeoffWalkFallGuard.canGlideWith(
				p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST));
		takeoffUnlimitedFall = canGlide;
		if (canGlide) BaritoneLocal.setUnlimitedFall(true);
		System.out.println("[Oleda][flight] 起飞点寻路开始 spot=" + takeoffSpot.toShortString() + " 玩家=" + fmt(p)
				+ " 起点距离=" + String.format(java.util.Locale.ROOT, "%.1f", pathStartDist)
				+ " 无限落差=" + canGlide + " 已换点=" + pathSpotSwitches);
	}

	/** 离开「寻路至起飞点」:起飞步行开的无限落差窗口必须关回去(无限落差只活在步行段内)。 */
	private static void endTakeoffWalk() {
		if (!takeoffUnlimitedFall) return;
		takeoffUnlimitedFall = false;
		BaritoneLocal.setUnlimitedFall(false);
	}

	/**
	 * 起飞步行段的下落保护(2026-12-20):无限落差一开,Baritone 会规划从任意高度直接跳下;玩家不能自由落体
	 * (摔伤/丢装备是红线)。与落地后的步行段同一套:下落中展翼(限流 200ms)、滑翔中朝起飞点受控缓降、
	 * 落地收翼交还 Baritone。判定和算式在 {@link TakeoffWalkFallGuard}。
	 */
	private static void tickTakeoffFallGuard(Minecraft mc, LocalPlayer p, long now) {
		if (!takeoffUnlimitedFall) return;
		if (p.onGround()) {
			if (p.isFallFlying()) p.stopFallFlying();
			return;
		}
		if (!p.isFallFlying()) {
			if (TakeoffWalkFallGuard.shouldOpenElytra(p.getDeltaMovement().y, p.fallDistance)
					&& now - lastTakeoffGlideAt > TakeoffWalkFallGuard.REOPEN_MS) {
				lastTakeoffGlideAt = now;
				p.startFallFlying();
				p.connection.send(new net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket(p,
						net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
				System.out.println("[Oleda][flight] 起飞步行:检测到大落差下落,自动展开鞘翅受控缓降 玩家=" + fmt(p));
			}
			return;
		}
		double dx = takeoffSpot.getX() + 0.5 - p.getX();
		double dz = takeoffSpot.getZ() + 0.5 - p.getZ();
		p.setYRot(TakeoffWalkFallGuard.yawTowards(dx, dz));
		p.setXRot(TakeoffWalkFallGuard.PITCH_DEG);
		FlightParams par = FlightParams.current();
		double gap = LandingDescent.groundGapBelow(mc, p);
		double cap = LandingDescent.safeSpeed(TakeoffWalkFallGuard.REQUESTED_DESCENT, gap, gap,
				par.descendSlowSpeed, par.descendMidThreshold, true);
		double[] v = TakeoffWalkFallGuard.glideVelocity(dx, dz, cap);
		p.setDeltaMovement(v[0], v[1], v[2]);
	}

	/**
	 * 走不到起飞点:换下一个点,而不是中止整趟(2026-12-20 主人同意)。旧做法是 Baritone 连续 3 次放弃就 abort ——
	 * 扫描认为能走、Baritone 实际走不了的那个点会让整趟白费。现在把它记进 {@link #alignRejected},
	 * 从玩家当前位置重扫;最多换 {@link #PATH_SPOT_SWITCH_MAX} 次,用尽才中止。
	 */
	private static void switchTakeoffSpot(Minecraft mc, LocalPlayer p, String why) {
		endTakeoffWalk();
		BaritoneLocal.cancel();
		if (pathSpotSwitches >= PATH_SPOT_SWITCH_MAX) {
			System.out.println("[Oleda][flight] 起飞点走不到,已换满 " + PATH_SPOT_SWITCH_MAX + " 次,中止: 原因=" + why
					+ " spot=" + takeoffSpot.toShortString() + " 玩家=" + fmt(p));
			abort(mc, "寻路中断(连续 " + (PATH_SPOT_SWITCH_MAX + 1) + " 个起飞点 Baritone 都走不到:" + why + ")");
			return;
		}
		pathSpotSwitches++;
		System.out.println("[Oleda][flight] 起飞点走不到,换下一个: 原因=" + why + " spot=" + takeoffSpot.toShortString()
				+ " 玩家=" + fmt(p) + " 水平距=" + String.format(java.util.Locale.ROOT, "%.1f",
				Math.hypot(takeoffSpot.getX() + 0.5 - p.getX(), takeoffSpot.getZ() + 0.5 - p.getZ()))
				+ " 高度差=" + (takeoffSpot.getY() - p.getY())
				+ " (第 " + pathSpotSwitches + "/" + PATH_SPOT_SWITCH_MAX + " 次)");
		alignRejected.add(takeoffSpot.asLong());
		takeoffSpot = null;
		takeoffScanSession = null;
		enter(State.TAKEOFF_SCAN);
	}

	/**
	 * 「寻路至起飞点」那一段的进度读数(用户口径 2026-12-20,实时显示寻路进度;1.13.135 画在 Loading 盒下方,
	 * 1.13.138 起画进 Loading 盒的背景,见 {@link #loadingBoxProgress})。-1 = 不显示;0..1 = 离起飞点的距离已经走完了多少。
	 * 寻路结束后停在 1(对准阶段),点火之后不再显示。
	 */
	public static double takeoffPathProgress() {
		if (!takeoffPathShown) return -1;
		if (state == State.PATH_TO_TAKEOFF) {
			LocalPlayer p = net.minecraft.client.Minecraft.getInstance().player;
			if (p == null || takeoffSpot == null || pathStartDist <= 0) return 0;
			return Math.max(0, Math.min(1, 1 - pathDistance(p, takeoffSpot) / pathStartDist));
		}
		return state == State.ALIGN ? 1 : -1;
	}

	/**
	 * Loading 盒背景进度条的读数(用户口径 2026-12-20:「整个 loading 动画的背景当进度条本体」「另外给降落后的
	 * 寻路收尾也加入这个进度显示」)。-1 = 这一段没有可显示的进度,盒子照旧;0..1 = 已经走完了多少。
	 * <ol>
	 * <li>「寻路至起飞点」那一段取 {@link #takeoffPathProgress}(对准时停在满格,点火后不再显示);</li>
	 * <li>落地后的两段步行取「离目标还剩多少 / 步行开始时有多远」:近距离不飞直接走过去的 {@code State.WALK_TO_TARGET},
	 *     和飞完降落后的寻路收尾(FlightController 的 WALK_TO_TARGET 相位)。</li>
	 * </ol>
	 */
	public static double loadingBoxProgress() {
		double takeoff = takeoffPathProgress();
		if (takeoff >= 0) return takeoff;
		if (state == State.WALK_TO_TARGET && walkTarget != null) {
			LocalPlayer p = net.minecraft.client.Minecraft.getInstance().player;
			return p == null ? 0 : WalkProgress.fraction(walkDistance(p, walkTarget), walkStartDist);
		}
		return controller == null ? -1 : controller.walkToTargetProgress();
	}

	/** 玩家到起飞点(脚格中心)的距离,格。 */
	private static double pathDistance(LocalPlayer p, BlockPos spot) {
		return Math.sqrt(p.distanceToSqr(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5));
	}

	private static boolean tickEnclosureProbe(Minecraft mc, LocalPlayer p, BlockPos feet) {
		if (landedTransitPoint == null || mc.level == null || !p.onGround()
				|| !chunksReady(mc, feet)) return false;
		if (enclosureFromLong != feet.asLong()) {
			clearEnclosureProbe();
			enclosureFromLong = feet.asLong();
		}
		if (enclosureInconclusive) return false;
		if (enclosureProbe == null) {
			enclosureProbe = new TransitEnclosure(feet, 16000, 48);
			System.out.println("[Oleda][transit] 起飞点未找到，开始封闭检测: "
					+ landedTransitPoint.label() + " feet=" + feet.toShortString());
		}
		TransitEnclosure.Result enclosure = enclosureProbe.step(
				mc.level, System.currentTimeMillis() + SCAN_SLICE_MS);
		if (enclosure == TransitEnclosure.Result.PENDING) {
			statusLine = "正在检查中转点出口";
			return false;
		}
		if (enclosure == TransitEnclosure.Result.ENCLOSED) {
			System.out.println("[Oleda][transit] 封闭检测确认: "
					+ landedTransitPoint.label() + " feet=" + feet.toShortString());
			handleEnclosedTransit(mc, p);
			return true;
		}
		enclosureInconclusive = true;
		System.out.println("[Oleda][transit] 封闭检测未证明全封闭: "
				+ landedTransitPoint.label() + " feet=" + feet.toShortString()
				+ " result=" + enclosure);
		return false;
	}

	private static void handleEnclosedTransit(Minecraft mc, LocalPlayer p) {
		handleBlockedTransit(mc, p, false);
	}

	/** Pure gate for the home fallback; kept separate so the retry boundary is testable. */
	static boolean shouldMarkHomeUnusable(boolean landedHome, boolean onGround, boolean chunksReady,
	                                      long elapsedMs, long retryWindowMs) {
		return landedHome && onGround && chunksReady && elapsedMs >= retryWindowMs;
	}

	private static void handleBlockedTransit(Minecraft mc, LocalPlayer p, boolean noTakeoff) {
		var point = landedTransitPoint;
		if (point == null) return;
        // Own homes may auto-blacklist. Public/registered points are session-skipped and
        // reported for admin review; they are never persisted as local blacklists here.
        String pointKey = point.pointKey();
          boolean ownHome = "home".equals(kindOf(point));
        if (ownHome) {
            cn.oleda.find.town.TownPoints.markClosedHome(point.command());
        } else {
            cn.oleda.find.town.TownPoints.enqueueEnclosureReport(kindOf(point), pointKey, point.command(),
                    p.getX(), p.getY(), p.getZ(), cn.oleda.find.town.TownCommandWatcher.dimOf(mc.level));
            if (!pointKey.isEmpty()) {
                cn.oleda.find.town.TownPoints.markTeleportDead(point.command());
            } else {
                cn.oleda.find.town.TownPoints.markClosedTownPoint(point.command());
            }
        }
		if (cn.oleda.find.town.TownTransitPlanner.withinWalkingTransitRange(
				p.getX(), p.getZ(), target.getX() + 0.5, target.getZ() + 0.5)) {
			say(mc, noTakeoff
					? "§e[本地飞行] 中转点无可用起飞点，目标在 200 格内，尝试步行到达"
					: "§e[本地飞行] 中转点封闭，目标在 200 格内，尝试步行到达");
			beginTransitWalk(mc);
			return;
		}
		enclosedTransitPoints.add(point.command());
        say(mc, "§e[本地飞行] " + point.label()
                + (noTakeoff ? " 已确认无可用起飞点" : " 已确认封闭")
                + (ownHome ? "，已列入个人 home 中转黑名单，可在设置解除" : "，已上报服务器待管理员确认"));
		if (!planPreTransit(mc)) abort(mc,
				noTakeoff ? "中转点无可用起飞点，未找到其它可用传送点" : "中转点封闭，未找到其它可用传送点");
	}

    private static String kindOf(cn.oleda.find.town.TownTransitPlanner.Candidate point) {
        String command = point.command();
        if (command.startsWith(cn.oleda.find.town.TownTransitPlanner.RELAY_PREFIX)) return "relay";
        if (command.equals("ts")) return "ts";
        if (command.equals("home")) return "home";
        return "phome";
    }

	private static void tickPathToTakeoff(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) {
			if (System.currentTimeMillis() - stateEnterAt > 120_000L) reset(mc);
			return;
		}
		long now = System.currentTimeMillis();
		if (now - stateEnterAt > 120_000L) {
			BaritoneLocal.cancel();
			abort(mc, "寻路到起飞点超时");
			return;
		}
		// 换点之后每个点各有 120s;再加一道所有点合计的上限(2026-12-20),免得一路换下去没完
		if (now - pathFirstAt > PATH_TOTAL_TIMEOUT_MS) {
			BaritoneLocal.cancel();
			abort(mc, "寻路到起飞点超时(已换 " + pathSpotSwitches + " 个起飞点,累计 "
					+ PATH_TOTAL_TIMEOUT_MS / 1000 + "s)");
			return;
		}
		// 无限落差开着时的下落保护:展翼 / 缓降 / 落地收翼。滑翔期间由它接管,落地后再回到下面的进度与重试逻辑
		tickTakeoffFallGuard(mc, p, now);
		if (p.isFallFlying()) return;
		// 进度追踪:水平接近起飞点就视为在推进(水里绕路/游泳比走路慢,超时放宽到 120s)
		double dist = Math.sqrt(p.blockPosition().distSqr(takeoffSpot));
		if (pathLastDist < 0 || dist < pathLastDist - 0.5) {
			pathLastDist = dist;
			pathProgressAt = now;
			pathRetryCount = 0; // 有新进度就重置重试计数
		}
		if (!p.blockPosition().closerThan(takeoffSpot, 1) && !BaritoneLocal.isIdle()) return;
		if (p.blockPosition().closerThan(takeoffSpot, 2)) {
			endTakeoffWalk();
			BaritoneLocal.cancel();
			System.out.println("[Oleda][flight] 起飞点寻路到达 spot=" + takeoffSpot.toShortString()
					+ " 玩家=" + fmt(p) + " 用时=" + (now - pathStartedAt) + "ms");
			enter(State.ALIGN);
			return;
		}
		// 〇.9.15:Baritone 空闲但未到达 ≠ 立刻失败。进水后其执行层会反复
		// UNREACHABLE 而放弃(见 pathRetryCount 注释),重发寻路给二次机会——
		// 重算常能换到绕水的陆路或重新出水;连续 3 次无进展才换点(2026-12-20 之前是中止整趟)。
		if (now - lastPathRetryAt < 2_000L) return;
		if (pathRetryCount >= 3) {
			switchTakeoffSpot(mc, p, "Baritone 反复放弃");
			return;
		}
		pathRetryCount++;
		lastPathRetryAt = now;
		System.out.println("[Oleda][flight] Baritone 中途放弃,重新寻路(第 " + pathRetryCount + "/3 次)");
		BaritoneLocal.pathTo(takeoffSpot);
	}

	/**
	 * 脚下 3×3 区块是否都已加载。未加载时客户端把方块读成空气,起飞点扫描(可站立地面 +
	 * 头顶净空)必然空手 —— 飞行前传送落地那一瞬间正是这个状态。
	 */
	private static boolean chunksReady(Minecraft mc, BlockPos feet) {
		if (mc == null || mc.level == null) return false;
		int cx = feet.getX() >> 4, cz = feet.getZ() >> 4;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (!mc.level.hasChunk(cx + dx, cz + dz)) return false;
			}
		}
		return true;
	}

	/**
	 * 对准(bot alignToTakeoffBlockCenter L1235-1339):逐 tick 速度控制走向块中心,
	 * ±0.05 内连续 4 tick 稳定 → 点火。不用 teleportTo——多人服客户端无传送权,会被服务端拉回。
	 *
	 * 运镜路径的起飞时序(用户 2026-09-13 拍板,与旧版顺序不同):
	 * ① 对准完成 → 黑幕渐显到**全黑**并等它黑透;
	 * ② 黑下点火,玩家一瞬间上天(此时**不**启动镜头动画);
	 * ③ 玩家越过后动画高度 → CINE_ASCENT 里才同瞬间「去黑 + 起镜」。
	 * 之所以把起镜推到③,是因为起飞那一瞬玩家就在起飞点正上方,镜头若此刻起,EXIT_BODY
	 * 的眼位起点会把玩家本体拍进去(穿帮);推到玩家已在动画高度之上再起镜,镜头从第 0 帧
	 * 就位于玩家下方且俯视 90°,拍不到本体。
	 */
	private static void tickAlign(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) return;
		long now = System.currentTimeMillis();
		if (now - stateEnterAt > 8_000L) {
			retryAlign(mc, p, "对准超时");
			return;
		}
		double cx = takeoffSpot.getX() + 0.5;
		double cz = takeoffSpot.getZ() + 0.5;
		double dx = cx - p.getX();
		double dz = cz - p.getZ();
		double dist = Math.sqrt(dx * dx + dz * dz);
		if (dist <= Math.min(0.05, FlightParams.current().alignTolerance)) {
			alignStableTicks++;
			p.setDeltaMovement(0, p.getDeltaMovement().y, 0);
			if (alignStableTicks < Math.max(4, FlightParams.current().alignStableTicks)) return;
            if (!TakeoffScan.clearanceAtCurrent(mc.level, takeoffSpot)
                    || Math.abs(p.getY() - takeoffSpot.getY()) > 1.0) {
                alignStableTicks = 0;
                takeoffScanSession = null;
                enter(State.TAKEOFF_SCAN);
                return;
            }
			if (!BaritoneLocal.isIdle()) BaritoneLocal.cancel();
			if (cineOn()) {
				// ① 对准完成即压黑;下一 tick 起等它黑透(硬超时兜底,低帧率不卡起飞)
				if (!blackoutArmed) {
					blackoutArmed = true;
					blackoutAt = System.currentTimeMillis();
					if (!TakeoffMask.isVisible()) TakeoffMask.show();
					TakeoffMask.requestTakeoffBlackout(TAKEOFF_BLACKOUT_MS);
					return;
				}
				if (!TakeoffMask.isOpaque()
						&& System.currentTimeMillis() - blackoutAt < BLACKOUT_WAIT_TIMEOUT_MS) {
					return;
				}
				// ② 黑下点火。锚点记在起飞这一刻:镜头动画稍后据此起镜
				takeoffAnchorFeet = new Vec3(p.getX(), p.getY(), p.getZ());
				takeoffAnchorEyeY = p.getEyeY();
				takeoffAnchorYaw = p.getYRot();
				takeoffAnchorPitch = p.getXRot();
				TakeoffChunkPin.pin(takeoffAnchorFeet.x, takeoffAnchorFeet.z,
						mc.level != null ? mc.level.dimension().identifier().toString() : null,
						mc.options != null ? mc.options.getEffectiveRenderDistance() : 8);
				FlightController.dbg("[起飞] 起飞点区块保留已布防 @ ("
						+ (int) takeoffAnchorFeet.x + "," + (int) takeoffAnchorFeet.z + ")");
				System.out.printf(java.util.Locale.ROOT,
                        "[Oleda][flight] 起飞对准完成 spot=%s player=(%.3f,%.3f,%.3f) xzError=%.4f stable=%d clearance=OK%n",
                        takeoffSpot.toShortString(), p.getX(), p.getY(), p.getZ(), dist, alignStableTicks);
			controller = new FlightController(mc, gearCheck, target,
						modeRiptide ? "riptide" : "firework",
						specifiedY != null ? specifiedY : FlightController.NO_Y);
				if (!controller.ignite()) {
					abort(mc, "起飞失败: " + controller.message);
					return;
				}
				takeoffInputActive = true;
				alignStableTicks = 0;
				blackoutArmed = false;
				photoArmed = false;
				photoDone = false;
				enter(State.CINE_ASCENT);
				return;
			}
			System.out.printf(java.util.Locale.ROOT,
                        "[Oleda][flight] 起飞对准完成 spot=%s player=(%.3f,%.3f,%.3f) xzError=%.4f stable=%d clearance=OK%n",
                        takeoffSpot.toShortString(), p.getX(), p.getY(), p.getZ(), dist, alignStableTicks);
			controller = new FlightController(mc, gearCheck, target,
					modeRiptide ? "riptide" : "firework",
					specifiedY != null ? specifiedY : FlightController.NO_Y);
			if (!controller.ignite()) {
				abort(mc, "起飞失败: " + controller.message);
				return;
			}
			takeoffInputActive = true;
			alignStableTicks = 0;
			enter(State.FLY);
			statusLine += " | 飞行中";
			return;
		}
		alignStableTicks = 0;
		if (blackoutArmed) {
			// 压黑途中被推出容差:取消本次起飞。注意**必须同时把黑幕退回去**——
			// 黑幕有自己的状态机,只清管理器的标志位的话,它已经压到全黑了会一直黑着,
			// 玩家对着黑屏重新对准(最多 8 秒)然后失败。requestUnopaque 会连续淡回透明。
			blackoutArmed = false;
			TakeoffMask.requestUnopaque();
		}
		// bot:速度 = min(0.08, dist*0.45),朝块中心推。
		// 2026-09-24 效率分析：0.08 格/拍（1.6 m/s，比潜行还慢）意味着离起飞点 1.5 格
		// 要磨 ~20 拍（1s）—— 这就是 7 趟日志里「对准」雷打不动 1.4-1.8s 的主要成分。
		// 远离时放开到 0.25（5 m/s，黑幕下玩家看不见），精度不受影响：
		// dist*0.45 本身在 dist<0.56 之后就已经小于 0.25，末段照旧按原速率收敛。
		// 看门狗(2026-12-05):离中心最近只要零点几秒;1.5s 内没有更接近就说明这个点到不了,
		// 与其干等到 8s 超时把整趟飞行废掉,不如现在就换点。
		if (dist < alignBestDist - 1e-4) {
			alignBestDist = dist;
			alignProgressAt = now;
		} else if (now - alignProgressAt > ALIGN_STALL_MS) {
			retryAlign(mc, p, "对准无进展");
			return;
		}
		double speed = Math.min(Math.max(FlightParams.current().alignMaxSpeed, 0.25), dist * 0.45);
		double vy = p.getDeltaMovement().y;
		// 扫描允许起飞点比起始高一格(STEP_UP_MAX=1),而对准只会水平推:玩家被顶在那格
		// 方块的侧面,离中心永远差着半格多。贴着它时起跳一次,水平推力照旧,落上去后再收敛。
		if (takeoffSpot.getY() > p.getY() + 0.001 && dist <= 1.25 && p.onGround() && !p.isInWater()) {
			vy = ALIGN_HOP_VELOCITY;
		}
		p.setDeltaMovement(dx / dist * speed, vy, dz / dist * speed);
	}

	/**
	 * 对准到不了起飞点中心时的退路。旧逻辑只有 8 秒硬超时,一到就把整趟飞行中止
	 * (2026-12-05 日志:中继落地后「对准 8.1s → 对准超时」,23 秒后原地重下才飞起来)。
	 * 现在把这个点记下不再选,换一个起飞点重来;重试用尽才中止。当时的处境写进日志,
	 * 下次再失败有据可查,不用再靠猜。
	 */
	private static void retryAlign(Minecraft mc, LocalPlayer p, String why) {
		double dx = takeoffSpot.getX() + 0.5 - p.getX();
		double dz = takeoffSpot.getZ() + 0.5 - p.getZ();
		boolean riding = p.getVehicle() != null;
		System.out.printf(java.util.Locale.ROOT,
				"[Oleda][flight] 对准失败(%s): spot=%s 高度差=%.2f 水平距=%.2f 玩家=(%.2f,%.2f,%.2f) "
					+ "地面=%s 水中=%s 载具=%s%n",
				why, takeoffSpot.toShortString(), takeoffSpot.getY() - p.getY(), Math.hypot(dx, dz),
				p.getX(), p.getY(), p.getZ(), p.onGround(), p.isInWater(),
				riding ? p.getVehicle().getName().getString() : "无");
		alignRejected.add(takeoffSpot.asLong());
		if (blackoutArmed) {
			blackoutArmed = false;
			TakeoffMask.requestUnopaque();
		}
		alignStableTicks = 0;
		if (alignRetryCount >= ALIGN_MAX_RETRIES) {
			abort(mc, "对准失败(起飞点到不了,已换点 " + alignRetryCount + " 次"
					+ (riding ? ";请先离开载具" : "") + ")");
			return;
		}
		alignRetryCount++;
		if (!BaritoneLocal.isIdle()) BaritoneLocal.cancel();
		takeoffScanSession = null;
		System.out.println("[Oleda][flight] 对准失败,换一个起飞点重试(第 " + alignRetryCount + "/" + ALIGN_MAX_RETRIES + " 次)");
		enter(State.TAKEOFF_SCAN);
	}

	// ── 运镜(〇.9.24,个性化"启用地点切换式镜头") ────────────────────────────

	/** 运镜总开关(默认关,不改变现有行为)。点位飞行且设置要求全屏进度条时强制关(用户口径:
	 *  点位传送默认走全屏进度条,而不是 GTA 动画;设置里可关掉换回运镜)。 */
	private static boolean cineOn() {
		if (waypointFullscreenForced()) return false;
		var cfg = OledaFind.config();
		return cfg != null && cfg.localTransitionCamera;
	}

	/** GTA 多段开关(默认关=单段平滑直达)。 */
	private static boolean gtaOn() {
		var cfg = OledaFind.config();
		return cfg != null && cfg.localGtaCamera;
	}

	/** 黑幕起飞中:黑下点火爬升,玩家越过动画高度才「去黑 + 起镜」(整个流程连贯无空档)。 */
	private static void tickCineAscent(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) return;
		if (System.currentTimeMillis() - stateEnterAt > 30_000L) {
			abort(mc, "黑幕起飞超时");
			return;
		}
		if (controller == null) {
			abort(mc, "起飞控制器丢失");
			return;
		}
		// 起飞三步物理泵(黑幕下同步点火,不等拉起完成)
		if (takeoffInputActive || controller.isTakeoffPending()) {
			takeoffInputActive = true;
			controller.consumeJump();
			if (controller.consumeLaunchIgnite()) controller.launchIgnite(p);
			if (!controller.isTakeoffInputActive()) takeoffInputActive = false;
		} else if (controller.consumeLaunchIgnite()) {
			controller.launchIgnite(p);
		}
		FlightController.Phase ph = controller.tick(System.currentTimeMillis());
		switch (ph) {
			case ARRIVED -> {
				abandonFreezeCapture();
				if (!TakeoffMask.isVisible()) TakeoffMask.show();
				TakeoffMask.requestOpaqueArrival();
				if (!arrivalBlackReady()) return; // 还没黑透:这一拍先别切机位
				if (ChatFeedback.shouldShow(commandFeedback, ChatFeedback.Level.COMPLETION)) {
					say(mc, "§a[本地飞行] " + arrivalText());
				}
				FlightCameraDirector.startArrival(
						new Vec3(p.getX(), p.getY(), p.getZ()), gtaOn());
				enter(State.CINE_ARRIVAL);
				return;
			}
			case EMERGENCY -> {
				releaseTakeoffInput(mc);
				abandonFreezeCapture();
				say(mc, "§e[本地飞行] 应急: " + controller.message + ",开始应急降落");
				enterEmergencyLanding(mc);
				return;
			}
			case FAILED -> {
				abandonFreezeCapture();
				abort(mc, controller.message);
				return;
			}
			default -> { }
		}
		// 越过动画高度:同一瞬间「黑幕渐显到完全透明」+「抬起镜头动画启动」,流程连贯。
		// 玩家此刻已在镜头动画终点之上,而镜头一路俯视 90°,所以从第 0 帧就拍不到玩家本体。
		double anchorY = takeoffAnchorFeet != null ? takeoffAnchorFeet.y : p.getY();
		// 本趟的锁定高度:默认锚点+60.5;起飞点过高(锚点+60.5 已到/超过巡航高度)时压低到
		// 巡航高度以下。**判据与传给镜头的 lockAlt 必须是同一个值**——否则会出现"判据已触发、
		// 镜头却还要继续爬到玩家上方"的错位,而那正好把玩家本体拍进画面。
		double cruiseY = FlightController.cruiseYFor(mc);
		double lockAlt = Math.max(8.0,
				Math.min(FlightCameraDirector.animationAltitude(), (cruiseY - 20.0) - anchorY));
		if (p.getY() >= anchorY + lockAlt) {
			TakeoffMask.requestUnopaque();
			if (cineOn() && takeoffAnchorFeet != null) {
				FlightCameraDirector.startAscent(takeoffAnchorFeet, takeoffAnchorEyeY,
						takeoffAnchorYaw, takeoffAnchorPitch,
						new Vec3(target.getX() + 0.5, target.getY() + 1, target.getZ() + 0.5),
						lockAlt, gtaOn());
			}
			enter(State.FLY);
			statusLine += " | 飞行中";
		}
	}

	/** 到达运镜中:压黑→切机位→下推,播完进淡出等待。 */
	private static void tickCineArrival(Minecraft mc) {
		if (mc.player == null) {
			abort(mc, "玩家不存在");
			return;
		}
		if (System.currentTimeMillis() - stateEnterAt > 12_000L) {
			// 超时兜底:走正常淡出等待,不直接跳 ARRIVED,保住淡出动画
			enter(State.CINE_OUT);
			return;
		}
		if (!FlightCameraDirector.isDone()) {
			// 回归揭示:PUSH 一开始黑幕就按 3.2s 往下淡,露出其下回归直播(含保持/入体段)
			if (FlightCameraDirector.phase() == FlightCameraDirector.CinePhase.PUSH && !cineRevealStarted) {
				TakeoffMask.requestReveal(3200L);
				cineRevealStarted = true;
			}
			return;
		}
		TakeoffMask.requestHide(); // 镜头已就位,黑幕反方向渐透明
		enter(State.CINE_OUT);
	}

	/** 淡出等待:黑幕播完淡出(自关)才真正复位,避免 requestHide 被 reset 掐掉。 */
	private static void tickCineOut(Minecraft mc) {
		if (!TakeoffMask.isVisible()) {
			enter(State.ARRIVED);
			return;
		}
		if (System.currentTimeMillis() - stateEnterAt > 3_000L) {
			TakeoffMask.hide();
			enter(State.ARRIVED);
		}
	}

	private static void tickFly(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) {
			abort(mc, "玩家不存在");
			return;
		}
		// 〇.9.30:运镜跟拍喂位(巡航镜头跟玩家头顶,附带地形可见性刷新)
		if (cineOn()) FlightCameraDirector.updateFollow(new Vec3(p.getX(), p.getY(), p.getZ()), p.getYRot());
		// 起飞三步物理泵驱动(0626 根因:keyPresses 注入会被下一 tick ClientInput.tick() 重建
		// 覆盖,跳跃永远无效=站桩。consumeJump 直接注入 vel.y + 显式发滑翔展开包,
		// 不再写玩家输入,窗口内只负责在离地展开滑翔后给一次点火)。
		boolean jumped = false;
		if (takeoffInputActive || controller.isTakeoffPending()) {
			takeoffInputActive = true;
			jumped = controller.consumeJump();
			if (jumped && !lastJumpLogged) {
				FlightController.dbg("[起飞] 注入跳跃(vy),等待离地");
				lastJumpLogged = true;
			}
			if (controller.consumeLaunchIgnite()) {
				FlightController.dbg("[起飞] 点火时刻到 @ " + fmt(p));
				controller.launchIgnite(p);
			}
			if (!controller.isTakeoffInputActive()) {
				takeoffInputActive = false;
			}
		} else if (controller.consumeLaunchIgnite()) {
			// 点火时序兜底(注入窗口已退出的场合)
			controller.launchIgnite(p);
		}
		FlightController.Phase ph = controller.tick(System.currentTimeMillis());
		// 定格:镜头动画跑完、机位钉死在最终点那一刻才拍。旧版按玩家 Y>300 触发,拍到的是
		// 拉起中途的取景(实测约 40.2 格高),锁定机位却在 60.5 格 —— 约 1.5× 变焦差,
		// 这就是"底图与机位明显错位"。改按动画结束触发后两者天然一致。
		if (cineOn() && !photoArmed && !photoDone && FlightCameraDirector.isAscentDone()) {
			TakeoffMask.beginFreezeCapture();
			photoArmed = true;
			photoArmedAt = System.currentTimeMillis();
		}
		if (photoArmed) {
			if (TakeoffMask.pollFreezeReady()) {
				photoArmed = false;
				photoDone = true;
				// 黑幕重新压暗与照片上屏同时起(用户:"完成上述后渐显模糊层…同时黑色遮罩渐显
				// 压暗")。放在就绪这一刻而不是布防那一刻,慢读屏时才不会压暗早已跑完。
				TakeoffMask.requestRedarken();
			} else if (System.currentTimeMillis() - photoArmedAt > 3_000L) {
				// 3s 看门狗:读屏+模糊正常在 300ms 内完成,3s 已经是明确失败。旧版 10s
				// 会让"拍不到照片"这段降级期拖到 10 秒(巡航全程无照片、也无压暗)。
				TakeoffMask.clearFreeze();
				photoArmed = false;
				photoDone = true;
				TakeoffMask.requestRedarken(); // 拍不到也要压暗,否则进度条读不出来
			}
		}
		// 进入逼近:预载目的地(黑幕保持"压暗档"不压全黑)。
		// 旧版这里就压到全不透明,于是**整个下降段**(实测 8 秒)都是盲黑——而那段黑屏
		// 并不是在加载(加载是瞬时的),只是在盖住飞机往下飞。现在只压暗,
		// 全黑推迟到真正要切机位那一刻(ARRIVED),黑屏从 12s 缩到约 4s。
		if (!approachBlacked && (ph == FlightController.Phase.APPROACH || ph == FlightController.Phase.DESCEND)) {
			approachBlacked = true;
			if (!TakeoffMask.isVisible()) TakeoffMask.show();
			cn.oleda.find.cinematic.FlightCameraDirector.invalidateLevelRenderer(Minecraft.getInstance());
		}
		switch (ph) {
			case ARRIVED -> {
				abandonFreezeCapture();
				if (cineOn()) {
					if (!TakeoffMask.isVisible()) TakeoffMask.show();
					TakeoffMask.requestOpaqueArrival();
					if (!arrivalBlackReady()) break; // 还没黑透:这一拍先别切机位
					if (ChatFeedback.shouldShow(commandFeedback, ChatFeedback.Level.COMPLETION)) {
						say(mc, "§a[本地飞行] " + arrivalText());
					}
					FlightCameraDirector.startArrival(
							new Vec3(p.getX(), p.getY(), p.getZ()), gtaOn());
					enter(State.CINE_ARRIVAL);
					break;
				}
				if (ChatFeedback.shouldShow(commandFeedback, ChatFeedback.Level.COMPLETION)) {
					say(mc, "§a[本地飞行] " + arrivalText());
				}
				TakeoffMask.requestHide();
				enter(State.CINE_OUT);
			}
			case EMERGENCY -> {
				releaseTakeoffInput(mc); // 应急可能发生在起飞注入窗口内,先还输入
				abandonFreezeCapture();
				say(mc, "§e[本地飞行] 应急: " + controller.message + ",开始应急降落");
				enterEmergencyLanding(mc);
			}
			case FAILED -> {
				abandonFreezeCapture();
				abort(mc, controller.message);
			}
			default -> { }
		}
	}

	// ── 应急降落 + 补给 ────────────────────────────────────────────────────

    private static final LandingDescent emergencyDescent = new LandingDescent();
    private static FlightParams emergencyParams = FlightParams.current();

	private static void enterEmergencyLanding(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null) return;
		if (controller != null) {
			try {
				controller.forceCleanup(p);
			} catch (RuntimeException ignored) {
			}
			controller.finishInterruptedProbe("EMERGENCY " + controller.message);
		}
		TakeoffMask.clearFreeze();
		photoArmed = false;
		photoArmedAt = 0;
		// 落点危险(岩浆/树叶/雪片顶等)直接走应急平台扫描兜底		// 3x3 平台扫描(允许 ±1 格落差):16 → 64 → 128
		BlockPos spot = findEmergencyPlatform(mc, p.blockPosition());
		if (spot == null) {
			abort(mc, "应急降落找不到平台");
			return;
		}
		// 记录平台目标;补给必须等真正落地后才开始(此前空中就私聊 bot,还会在
		// 落地回调里二次触发,造成双重补给)
		emergencyPlatform = spot;
        emergencyDescent.reset();
        emergencyParams = FlightParams.current();
		statusLine = "应急降落";
		// 起飞点保留必须在这里解除:应急降落已经离开运镜流程,再挡着卸载会误伤应急落点附近
		TakeoffChunkPin.clear();
		// 〇.9.24:应急走受控滑翔不走运镜,镜头归还玩家(enter 钩子不覆盖此分支,显式复位)
		FlightCameraDirector.reset();
		enter(State.EMERGENCY_GLIDE);
	}

	/** 应急滑翔中:每帧受控朝平台下降(FLY 已退出,此函数在 EMERGENCY_GLIDE 状态每 tick 调用)。 */
	private static void tickEmergencyGlide(Minecraft mc) {
		LocalPlayer p = mc.player;
		BlockPos platform = emergencyPlatform;
		if (p == null || platform == null) {
			reset(mc);
			return;
		}
		if (System.currentTimeMillis() - stateEnterAt > 120_000L) {
			abort(mc, "应急降落超时");
			return;
		}
		// 落地判定:在平台上或 6 格内着地(〇.9.18:落地即淡出遮罩)
		if (p.onGround() && p.blockPosition().closerThan(platform, 6)) {
			emergencyPlatform = null;
			TakeoffMask.requestHide();
			if (ChatFeedback.shouldShow(commandFeedback, ChatFeedback.Level.PROGRESS)) {
				say(mc, "§e[本地飞行] 已落地,开始补给");
			}
			startRestock(mc);
			return;
		}
		if (p.onGround()) {
			// 落地但偏离平台:就近取补给,不再强行走过去
			emergencyPlatform = null;
			TakeoffMask.requestHide();
			if (ChatFeedback.shouldShow(commandFeedback, ChatFeedback.Level.PROGRESS)) {
				say(mc, "§e[本地飞行] 已落地(偏离平台,就地补给)");
			}
			startRestock(mc);
			return;
		}
        // Apply the slow safety cap before requesting a closed elytra to reopen.
        emergencyDescent.tick(mc, p, platform, emergencyParams);
        if (!p.isFallFlying()) {
            long now = System.currentTimeMillis();
            if (now - lastReopenAt > 200) {
                p.startFallFlying();
                p.connection.send(new ServerboundPlayerCommandPacket(p,
                        ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
                lastReopenAt = now;
            }
        }
    }

	private static BlockPos findEmergencyPlatform(Minecraft mc, BlockPos from) {
		for (int radius : FlightController.PLATFORM_SCAN_RADII) {
			BlockPos found = scanPlatform(mc, from, radius);
			if (found != null) return found;
		}
		return null;
	}

	/** 3x3 平台(每格脚下整块/±1 落差、上方 2 格净空、无岩浆/岩浆块/火)。 */
	private static BlockPos scanPlatform(Minecraft mc, BlockPos center, int radius) {
		for (int r = 2; r <= radius; r += 2) {
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue; // 环形
					BlockPos c = center.offset(dx, 0, dz);
					c = surfaceAt(mc, c);
					if (c == null) continue;
					if (isSafe3x3(mc, c)) return c;
				}
			}
		}
		return null;
	}

	private static BlockPos surfaceAt(Minecraft mc, BlockPos col) {
		for (int y = Math.min(mc.level.getMaxY(), col.getY() + 24); y >= mc.level.getMinY(); y--) {
			BlockPos pos = new BlockPos(col.getX(), y, col.getZ());
			var st = mc.level.getBlockState(pos);
			if (st.isAir()) continue;
			if (st.liquid()) return null; // 水面/岩浆不作为应急平台
			// 危险顶面按方块身份判(名字判定会误伤「火把」等,且随语言漂移;2026-09-21 整改)
			if (FlightController.dangerousLandingSurface(st)) return null;
			return pos.above();
		}
		return null;
	}

	private static boolean isSafe3x3(Minecraft mc, BlockPos top) {
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				BlockPos base = top.offset(dx, 0, dz);
				BlockPos ground = base.below();
				var st = mc.level.getBlockState(ground);
				if (st.isAir() || st.liquid()) return false;
				// 允许 ±1 格落差:检查 3x3 内地面高度差 ≤1
				if (Math.abs(ground.getY() - (top.getY() - 1)) > 1) return false;
				if (!mc.level.getBlockState(base).isAir() || !mc.level.getBlockState(base.above()).isAir()) return false;
			}
		}
		return true;
	}

	/** 聊天指令驱动补给:msg 修理机器人 !修装备 / !取 烟花 N → tpa 同意 → 后退 → 监听完成 → 重飞。 */
	private static void startRestock(Minecraft mc) {
		// 「自动补给」关闭时不发请求,转人工:玩家自己 msg 修理 bot,完成后重按起飞键。
		// RESTOCK 态仍进入(等待玩家手动完成),但不发任何聊天指令。
		if (!OledaFind.config().localAutoRestock) {
			enter(State.RESTOCK);
			statusLine = "等待手动补给(完成后按起飞键继续)";
			say(mc, "§e[本地飞行] 自动补给已关闭,请自行联系修理 bot;完成后按起飞键继续");
			supply = ChatSupplyService.manualWait(mc, LocalFlightManager::onWarehouseMsg);
			return;
		}
		enter(State.RESTOCK);
		statusLine = "聊天指令补给中";
		String bot = OledaFind.config().warehouseApiUrl;
		String fallback = OledaFind.config().warehouseLoginPassword;
		boolean needFireworks = lastModeFirework;
		int amount = needFireworks ? Math.max(6, lastFireworkNeeded) : 0;
		supply = new ChatSupplyService(mc, bot, fallback, amount, LocalFlightManager::onWarehouseMsg);
		supply.start();
	}

	private static void onWarehouseMsg(String msg) {
		pendingWarehouseMsg = msg;
	}

	// ── 杂项 ───────────────────────────────────────────────────────────────

	/**
	 * 穿鞘翅(服务器记账):QUICK_MOVE(原版 shift-click 自动装备盔甲)。
	 * 不用 SWAP——其 button 0-8 是热栏槽序号不是盔甲槽;绝不 setItemSlot 直改——
	 * 客户端直改服务端不知情,滑翔会被服务器判无效。
	 *
	 * <p><b>「穿着的就够用」必须与 {@link GearCheck#check} 的候选口径一致</b>（>5% 且有经验修补），
	 * 不能只看「是不是鞘翅」：旧实现那样会在「胸上是坏翅 / 无修补翅、背包有好的」时直接早退，
	 * 带着坏翅起飞 → 首 tick 即应急（评审 2026-09-23 抓出）。
	 *
	 * @return -1 = 不需要动作（穿着的就够用 / 没得换）；&gt;=0 = 刚对这把槽位发出 QUICK_MOVE，
	 *         调用方应停一拍回验后再起飞
	 */
	private static int ensureElytraWorn(Minecraft mc, LocalPlayer p, int elytraSlot) {
		ItemStack chest = p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST);
		if (!chest.isEmpty() && GearCheck.isWorthyElytra(chest)) return -1;
		if (elytraSlot < 0) return -1;
		var items = p.getInventory().getNonEquipmentItems();
		ItemStack elytra = elytraSlot < items.size() ? items.get(elytraSlot) : ItemStack.EMPTY;
		if (elytra.isEmpty() || !GearCheck.isElytraStack(elytra)) return -1;
		// SWAP 的 button 0-8 是热栏槽序号(40=副手),不是盔甲槽——统一用 QUICK_MOVE
		// (原版 shift-click 语义:服务端自动把鞘翅装入胸甲槽,旧胸甲退回背包,不丢装备)
		mc.gameMode.handleContainerInput(p.inventoryMenu.containerId, elytraSlot, 0,
				ContainerInput.QUICK_MOVE, p);
		return elytraSlot;
	}

	/** 换手到指定槽(服务器记账):hotbar 直选(自动同步 carried item),背包槽 SWAP。 */
	private static void swapToHotbar(Minecraft mc, LocalPlayer p, int slot) {
		if (slot < 0) return;
		var inv = p.getInventory();
		if (slot < 9) {
			inv.setSelectedSlot(slot);
			return;
		}
		int hotbar = inv.getSelectedSlot();
		if (hotbar < 0 || hotbar > 8) hotbar = 0;
		mc.gameMode.handleContainerInput(p.inventoryMenu.containerId, slot, hotbar,
				ContainerInput.SWAP, p);
	}

	private static String fmt(LocalPlayer p) {
		return "(" + String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f", p.getX(), p.getY(), p.getZ()) + ")";
	}

	/** 到达聊天文案:优先用 FlightController 的实况变体(步行 / 水面 / 落点偏移 N 格),
	 *  它如实反映"到了哪、差多少" —— 不再一律报「已到达目标」掩盖偏差(2026-09-23 用户反馈)。 */
	private static String arrivalText() {
		return controller != null && !controller.message.isBlank() ? controller.message : "已到达目标";
	}

	private static void say(Minecraft mc, String text) {
		if (mc.player != null) {
			mc.gui.hud.getChat().addClientSystemMessage(cn.oleda.find.HudText.component(Component.literal(text)));
		}
		System.out.println("[Oleda][localflight] " + text);
	}
}
