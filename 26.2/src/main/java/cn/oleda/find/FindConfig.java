package cn.oleda.find;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 模组设置：默认常显的类型集合 + 主开关 + 每个类型最多标点数。
 * 持久化于 <gameDir>/config/oleda/settings-lite.json（Lite 独立文件，不迁移旧设置）。
 */
public final class FindConfig {

	public static final String DIR_NAME = "oleda";
	/**
	 * Lite 用独立的设置文件：Lite 会强制「只走本地飞行」「只留 GTA 转场」，写回正式版的 settings.json
	 * 会改变玩家换回正式版后的行为。数据目录（设备密钥、小镇档案、壁纸）仍然共用。
	 */
	public static final String LITE_SETTINGS_FILE = "settings-lite.json";
	public static final String DATA_FILE = "worldgen.xfg";

	public boolean loadOfflinePackage = true;
	public boolean showConnectionLines = true;
	public boolean followProjectileTracking = false;
	public float lineWidth = 5.0f;
	public float lineSmoothing = 1.0f;
	public long temporaryLineDurationMs = 5000L;
	public int maxTemporaryLines = 8;
	/** Fast-arrival user API settings. */
	public boolean fastArrivalEnabled = true;
	/** 20260906 服务端加固:3011 只绑服务器回环不再对玩家开放,玩家统一走公网域名 /api 挂载(https 经 Cloudflare)。 */
	public String fastArrivalApiUrl = "https://edge.olela.online/api";
	/** @deprecated 动态密钥体系后不再使用;保留字段仅为旧配置文件兼容。 */
	@Deprecated public String fastArrivalToken = "olela-fast-arrival-local-v1";
	/** 玩家动态密钥的 kid(服务端签发,明文存——kid 是哈希前缀,不泄漏密钥)。 */
	public String fastArrivalKid = "";
	/** 玩家动态密钥的密文本体(DeviceKeyStore 的 AES-GCM 封装)。 */
	public String fastArrivalKeyEnc = "";
	/** The account that owns the encrypted key. Empty means legacy and must re-enroll. */
	public String fastArrivalKeyOwnerUuid = "";
	public String fastArrivalKeyOwnerName = "";
	/** 是否拦截原版 /tp 并转为快速到达。默认 false：不劫持任何服务器的原版 tp；无作弊服务器请用 /xtp。 */
	public boolean fastArrivalInterceptTp = false;
	/** 地图传送接管(2026-09-19):Xaero 小地图/世界地图 里的传送按钮走快速到达(独立于 /tp 拦截开关)。默认开。 */
	public boolean xaeroTeleportIntercept = true;
	/** 地图传送接管:VoxelMap(体素地图)的传送按钮走快速到达。没装 VoxelMap 时本项无影响。默认开。 */
	public boolean voxelmapTeleportIntercept = true;
	/** bot 到达并发出 /tpahere 后，客户端自动替玩家同意。默认 true。 */
	public boolean fastArrivalAutoAccept = true;
	/** 允许本地运行(beta)：快速到达不再向 bot 下单，由客户端本地飞行执行；
	 *  但**飞行参数与离线数据密钥仍走服务器会话校验获取**(2026-09-19 起,本地模式不绕门控)。 */
	public boolean fastArrivalLocalRun = false;
	/** 自动按维度、三叉戟及鞘翅耐久选择本地飞行或 bot。 */
	public boolean fastArrivalAutoSelect = true;
	/** 选择飞行模式(2026-12-23):0=自动(三叉戟优先,没有合格三叉戟改用烟花) 1=三叉戟 2=烟花。
	 *  旧配置里的 localFireworkPreferred=true 读入时迁移为「烟花」。 */
	public int localFlightMode = 0;
	/** 本地飞行补给:修理机器人名(缺装时 msg 它 !修装备)。 */
	public String warehouseApiUrl = "XMCBot01";
	/** 本地飞行:无视是否穿戴鞘翅——开启后装备检查仍验鞘翅存在,但不自动替换/穿脱
	 *  胸部装备(适配服务器「装备融合」件:下界合金胸甲+鞘翅,物品 ID 非鞘翅)。 */
	public boolean localSkipElytraEquip = false;
	/** 本地飞行:自动补给——落地缺装时自动 msg 修理 bot;关闭则提示玩家手动操作。 */
	public boolean localAutoRestock = true;
/** Lite：激流烟花功能的总开关，默认关。开了之后 X 键才切换激流烟花模式（见 RiptideFireworkController）。 */
	public boolean riptideFireworkFeatureEnabled = false;
	/** 全屏飞行遮罩:开等于飞行全程壁纸黑幕加底部通栏进度;关等于只显示右上小面板无遮罩。 */
	public boolean localFullscreenProgress = true;
	/** 三叉戟视觉:巡航段仅客户端本地视觉蓄力(零网络包);如感觉卡顿请关闭。 */
	public boolean localTridentVisual = true;
	/** 进入本地起飞流程后屏蔽原版三叉戟投掷/激流/雷鸣/回收等全部音效。默认开启。 */
	public boolean suppressTridentSoundsDuringFlight = true;
	/** 飞行复盘遥测(2026-10-10):把每趟飞行的关键事件(每发结算判定/接替期/速度包线/
	 *  趟末小结)写成 config/oleda/flight-telemetry.jsonl,供离线复盘调参;默认开。 */
	public boolean flightTelemetry = true;
	/** 全流程记录(2026-10-13 主人指令「用户操作和发包全流程」):飞行会话(自动/手飞)期间记录
	 *  收发动作包(pkt:踢循环 USE/RELEASE/挥手/展鞘翅 + 服务器冲量 motion + 拽人校正 teleport)、
	 *  按键变化(key:区分 src=程序/本人)、操作事件(op),写同一 telemetry 文件;默认开。 */
	public boolean flightPacketLog = true;
	/** 包记录-详细模式:连每 tick 的移动包(ServerboundMovePlayerPacket)也记;量大,排查时才开。 */
	public boolean flightMoveVerbose = false;
	/** 个性化(〇.9.19):仅用本地壁纸——开启后飞行遮罩只随机玩家壁纸目录
	 *  (config/oleda/wallpapers)的图,不含 mod 内置的几张。 */
	public boolean localWallpaperOnly = false;
	/** 个性化(〇.9.24):地点切换式镜头——起飞/到达改用 GTA 式运镜(自带裁剪移植,
	 *  无需另装),替代黑遮罩底图动画;巡航镜头静态高斯模糊+压暗。默认关。 */
	public boolean localTransitionCamera = false;
	/** 个性化(〇.9.24):类 GTA 多段式镜头——开=完整多段闪现,关=单段平滑直达。默认关。 */
	public boolean localGtaCamera = false;
	/** 新安装必须先明确选择飞行画面；旧设置缺少此键时按已配置兼容。 */
	public boolean flightVisualConfigured = false;
	/** 设置飞行画面后，仅在第一次真正触发飞行时显示一次右上角提醒。 */
	public boolean flightVisualFirstUseNoticeShown = false;
	/** First-ever flight setup completed; show the selector usage guide on the next open. */
	public boolean selectorUsageGuidePending = false;
	/** Cumulative milliseconds the selector guide was actually visible. */
	public long selectorUsageGuideElapsedMs = 0L;
	/** 个性化(〇.9.31):遮罩压暗档——0=浅,1=中(默认),2=深;只缩放半透明黑幕峰值,不透明压黑不受影响。 */
	public int localMaskDimLevel = 1;
	/** 定格模糊强度(高级界面:0=轻,1=中(默认),2=重;巡航照片 CPU 预模糊档位)。 */
	public int localTestSliderA = 1;
	/** 测试滑块 B/C(高级界面 throwaway:三档 0/1/2,默认 1,仅调参试验用)。 */
	public int localTestSliderB = 1;
	public int localTestSliderC = 1;
	/** 本地飞行补给:备用修理机器人名(首个不在线时用它)。 */
	public String warehouseLoginPassword = "";
	/** 云仓库单次 HTTP 请求超时毫秒。 */
	public int warehouseRequestTimeoutMs = 12000;
	/** 云仓库任务进度轮询间隔毫秒。 */
	public int warehousePollMs = 1500;
	/** 激流强化兼容关键词，逗号分隔；只匹配真实附魔注册名/显示名，标准 ID 为 momo:riptide。 */
	public String riptideEmpoweredKeywords = "激流强化";
	/** 选曲界面(Phigros 复刻):列表 snap 到整行的时长(ms)。 */
	public int phigrosSnapMs = 300;
	/** 选曲界面:曲绘条跟随列表的时间常数(ms)——越大越"慢半拍"。
	 *  <p>2026-10-01 按参考视频（一次换歌的揭示扫掠 ≈ 257ms）从 450 收到 340；
	 *  同日再收 340 → 240（用户「很强的物理效果、不跟手」：拖动已改为 1:1 跟手，
	 *  这里只管松手后的落位尾巴，对齐参考「松手 ≈0.32s 补位」的量级）。 */
	public int phigrosStripLagMs = 240;
	/** 选曲界面:snap 缓动名,见 cn.oleda.find.phigros.PgEase#byName。 */
	public String phigrosSnapEase = "outQuint";
	/** 选曲界面:竖直拖动多少设计像素等于一行。 */
	public float phigrosDragPxPerRow = 230f;
	/** 选曲界面:缩放模式 contain / cover / stretch。 */
	public String phigrosFit = "contain";
	/** 选曲界面:字号整体倍率(原版字体与参考字体不同族,进游戏按目测微调)。 */
	public float phigrosFontScale = 1.0f;
	/** 选曲界面:文字基线抬降(设计像素,正数往下)。 */
	public float phigrosFontBaseline = 0f;
	/** 选曲界面:进场时单层动画时长(ms)。整段进场 = phigrosStaggerMs×2 + phigrosListStaggerMs + 本值。 */
	public int phigrosPresentMs = 240;
	/** 选曲界面:出场时单层动画时长(ms)。出场倒序。 */
	public int phigrosExitMs = 200;
	/** 选曲界面:相邻两层的起始错峰间隔(ms)。0 = 三层一起动。默认 80 → 55。 */
	public int phigrosStaggerMs = 55;
	/** 选曲界面:左侧曲目列表**逐行**错峰的总跨度(ms),从最上面一行到最后一行。
	 *  按可见行数摊,所以曲目多少都只占这么长。0 = 整片一起淡,没有级联。默认 160 → 100。 */
	public int phigrosListStaggerMs = 100;
	/** 快捷模式:切换显示的时长(ms)。
	 *  2026-11-01（主人第 5 条「根本看不到任何模式切换动画」）：默认 30 被
	 *  {@code PgSwapController.applyConfig} 夹到 120ms —— 列表整列滑移 220 设计像素，
	 *  120ms 只剩 7 帧，实机几乎看不出过渡。默认值改为 220ms，夹紧区间放到 [140, 400]，
	 *  跨多格再按格数线性加长（见 {@code taperForHop}）。 */
	public int phigrosModeGlideMs = 220;
	/** 快捷模式:模式切换时整块界面的横向位移(设计像素)。 */
	public float phigrosModeSwapPx = 220f;
	/** 选曲界面:卡片条行程 = 本值 × 列表行距。默认 5.13 = 一个窗口高。
	 *  见 PgLayout.CARD_STEP：只有行程 ≥ 窗口高时，两首之间的**硬接缝**才会从窗口一边
	 *  扫到另一边（那才是参考视频里的"裁切感"），而且不会出现「上半窗归谁」的离散翻转。
	 *  调小会让窗口里长期压着两张曲绘、翻转时内容跳变。 */
	public float phigrosCardStepRows = 5.13f;
	/** 点位选择界面(2026-09-21,原 Phigros 界面):确认传送二次确认——选好点位后右键弹出
	 *  确认框(再次左键确认/右键取消);关闭后右键直接发起传送。默认开(用户要求)。 */
	public boolean waypointTeleportConfirm = true;
	/** 点位界面开合过渡的音效：用原版水晶音效按相位触发（对原模组音频零复制）。默认开。 */
	public boolean phigrosTransitionSound = true;
	/**
	 * 过渡碎片用"冻结帧镜像采样"：把开合那一刻的画面抓成纹理，碎片里映出来。
	 * 关掉（或抓帧失败）就走纯色碎片 —— 强制降级，不会黑屏也不会崩。默认开。
	 */
	public boolean phigrosFrameCapture = true;
	/**
	 * 分层视差（计划 C / 规格 D3）：卡面按深度卷曲缩放 + 远端轻微降透明度、背景投影随位移反向让开。
	 * 默认开（用户口径「v1 就加」）；<b>关掉即完全回到改动前的平面渲染</b>（点位于技能两个界面同时生效）。
	 */
	public boolean phigrosDepthParallax = true;
	/**
	 * 点位选择界面用哪一版(2026-12-13):0 = 新界面(默认),1 = 旧界面(开始单版本微调之前、三版本一致的那一版样子),
	 * 2 = 2D 界面(平面整页,原来按 P 打开的那一页;背景机器模糊图固定开、贴齐右下角、不上下移动)。
	 * 只换样子,操作和流程仍是现在的。档位常量与读写见 SettingModes.selectorUi。
	 */
	public int phigrosSelectorUi = 0;
	/**
	 * 新界面三维页要不要铺那层背景机器模糊(2026-12-13 深夜,主人:「这个东西加个开关在设置,默认开启新界面的模糊机器图片」):
	 * 默认开。旧界面铺的是远景大屏、「2D 界面」的背景机器模糊图固定开,都不看这一项。由 PgRenderer.applyAppearanceConfig
	 * 读进 PgSelectorUi.sceneWash。
	 */
	public boolean phigrosSceneWash = true;
	/**
	 * 白空间增强景深（2026-10-18 修订）：分组深度 + 卡片图窗视差。
	 * <p>不再叠加通用科幻 HUD 装饰，只让点位界面原本的黑白/斜切/艺术字语言在空间里分层。
	 * 关掉即回到 87a28f9 的经典平面深度，用于 A/B 对比。默认开。
	 */
	public boolean whitespaceDepthEnhanced = true;
	/** 点位选择界面:点位传送飞行默认走全屏进度条(关 = 使用个性化里的运镜/GTA 动画)。默认开。 */
	public boolean waypointFlightFullscreen = true;
	public boolean masterOn = true;
	/** 小镇(2026-09-24):手动配置的小镇名(自动识别不出/识别错时的兜底;空 = 自动识别)。 */
	public String myTown = "";
	/** 小镇:飞行前点位比对——目标够远时先传送到最近的可用点(bot 快速三维移动同款)。默认开。 */
	public boolean townPreTeleport = true;
	/** 小镇:数据可能不完整时的提示(进服后一天一次,橙色)。默认开。 */
	public boolean townWarningDaily = true;
	/** 兼容守卫：装了 Tweakeroo 时，它的「伪潜行」（把本地玩家在方块边缘按潜行防摔夹住）
	 *  会卡住内置寻路（男中音，localflight 起飞前走位用）—— 男中音在寻路期间自动把它关掉。
	 *  没装 Tweakeroo 就什么都不做（面向大众：不影响没装的人）。关掉本键 = 交还手动控制。 */
	public boolean tweakerooFakeSneakGuard = true;
	/** 开发者模式（2026-10-23 设置界面重做）：开启后显示诊断/调试项（灰白 + 名称后 *）。 */
	public boolean developerMode = false;
	/** 进游戏时的资源校验(2026-12-13 加的开关)。2026-12-19 主人:「资源校验以后默认关闭除非设置内高级内打开开关」——
	 *  默认关:不算已装资源的校验值,右上角也不弹「资源校验」卡片;只做版本比对,升级照常,启动更快。
	 *  打开:每次进游戏重算资源包和界面资源的校验值并显示那张卡片(资源损坏会自动重新下载)。 */
	public boolean launchIntegrityCheck = false;
	/** 通过服务器授权时要不要弹「服务器注册成功」(2026-12-19 主人:默认不弹,只在第一次安装那次连接成功时显示)。 */
	public boolean launchServerCheckNotice = false;
	/** 开发者选项：仅控制右下角激流烟花蓄力提示 HUD，默认关闭；不控制 X 键模式本身。 */
	public boolean riptideFireworkEnabled = false;
	/** 设置界面上次停留的分类 id（下次打开直接定位）。 */
	public String settingsHomeTab = "find";
	public int maxPerType = 1500;
	public int maxRadius = 30000; // 距玩家多少格内的结构才打标
	public int refreshDistance = 4096; // 玩家移动多少格后重刷最近点
	/** Persisted destination shared by both supported game versions. */
	public int targetX;
	public int targetY;
	public int targetZ;
	public String targetName = "";
	public String targetWaypointId = "";
	public String targetTypeKey = "";
	public String targetDimension = "";
	private boolean hasTarget;
	/** HUD 右侧轮播小贴士（每 6 秒切换一条）。Lite 没有设置界面：手改 settings-lite.json 的 "tips" 数组。 */
	private static final List<String> DEFAULT_TIPS = List.of(
			"Tips:可乐猫是猫",
			"连续按3次跳跃键+背包键可退出任务",
			"地图上右键可以直接传送",
			"右Alt键能中断飞行任务",
			"tips可以自定义哦",
			"椰汁城人能飞",
			"/xtp能直接飞到坐标",
			"这是一条tips",
			"oleda的很多都能自定义！",
			"感谢hay的赞助。");
	public final List<String> tips = new ArrayList<>(DEFAULT_TIPS);
	/** 设置界面 Tips 输入框清空时回填的内置默认(〇.9.19)。 */
	public static List<String> builtInTips() {
		return DEFAULT_TIPS;
	}
	public final Set<String> enabledTypes = new LinkedHashSet<>();

	private final Path dir;

	public FindConfig(Path gameDir) {
		this.dir = gameDir.resolve("config").resolve(DIR_NAME);
	}

	public Path dataFile() {
		return dir.resolve(DATA_FILE);
	}

	public Path dataDirectory() {
		return dir;
	}

	public void ensureDataDirectory() throws IOException {
		Files.createDirectories(dir);
	}

	public Path settingsFile() {
		return dir.resolve(LITE_SETTINGS_FILE);
	}


	public boolean hasTarget() {
		return hasTarget && !targetWaypointId.isBlank();
	}

	public void setTarget(int x, int y, int z, String name, String waypointId, String typeKey, String dimension) {
		targetX = x;
		targetY = y;
		targetZ = z;
		targetName = name == null ? "目标" : name;
		targetWaypointId = waypointId == null ? "target" : waypointId;
		targetTypeKey = typeKey == null ? "" : typeKey;
		targetDimension = dimension == null ? "" : dimension;
		hasTarget = true;
	}

	public void clearTarget() {
		hasTarget = false;
		targetName = "";
		targetWaypointId = "";
		targetTypeKey = "";
		targetDimension = "";
	}

	public boolean isTypeEnabled(String set) {
		return masterOn && (enabledTypes.contains(set)
				|| enabledTypes.contains("结构|" + set)
				|| enabledTypes.contains("群系|" + set));
	}

	public void save() {
		try {
			normalizeLineOptions();
			forceLitePolicy();
			Files.createDirectories(dir);
			JsonObject o = new JsonObject();
			o.addProperty("loadOfflinePackage", loadOfflinePackage);
		o.addProperty("showConnectionLines", showConnectionLines);
			o.addProperty("followProjectileTracking", followProjectileTracking);
			o.addProperty("lineWidth", lineWidth);
			o.addProperty("lineSmoothing", lineSmoothing);
			o.addProperty("temporaryLineDurationMs", temporaryLineDurationMs);
		o.addProperty("maxTemporaryLines", maxTemporaryLines);
		o.addProperty("fastArrivalEnabled", fastArrivalEnabled);
		o.addProperty("riptideFireworkFeatureEnabled", riptideFireworkFeatureEnabled);
		o.addProperty("fastArrivalApiUrl", fastArrivalApiUrl);
		o.addProperty("fastArrivalToken", fastArrivalToken);
		o.addProperty("fastArrivalKid", fastArrivalKid);
		o.addProperty("fastArrivalKeyEnc", fastArrivalKeyEnc);
		o.addProperty("fastArrivalKeyOwnerUuid", fastArrivalKeyOwnerUuid);
		o.addProperty("fastArrivalKeyOwnerName", fastArrivalKeyOwnerName);
		o.addProperty("fastArrivalInterceptTp", fastArrivalInterceptTp);
		o.addProperty("xaeroTeleportIntercept", xaeroTeleportIntercept);
		o.addProperty("voxelmapTeleportIntercept", voxelmapTeleportIntercept);
		o.addProperty("fastArrivalAutoAccept", fastArrivalAutoAccept);
		o.addProperty("fastArrivalLocalRun", fastArrivalLocalRun);
		o.addProperty("fastArrivalAutoSelect", fastArrivalAutoSelect);
		o.addProperty("localFlightMode", localFlightMode);
		o.addProperty("localSkipElytraEquip", localSkipElytraEquip);
		o.addProperty("localAutoRestock", localAutoRestock);
		o.addProperty("localFullscreenProgress", localFullscreenProgress);
		o.addProperty("localTridentVisual", localTridentVisual);
		o.addProperty("suppressTridentSoundsDuringFlight", suppressTridentSoundsDuringFlight);
		o.addProperty("localWallpaperOnly", localWallpaperOnly);
		o.addProperty("localTransitionCamera", localTransitionCamera);
		o.addProperty("localGtaCamera", localGtaCamera);
		o.addProperty("flightVisualConfigured", flightVisualConfigured);
		o.addProperty("flightVisualFirstUseNoticeShown", flightVisualFirstUseNoticeShown);
		o.addProperty("selectorUsageGuidePending", selectorUsageGuidePending);
		o.addProperty("selectorUsageGuideElapsedMs", selectorUsageGuideElapsedMs);
		o.addProperty("localMaskDimLevel", localMaskDimLevel);
		o.addProperty("localTestSliderA", localTestSliderA);
		o.addProperty("localTestSliderB", localTestSliderB);
		o.addProperty("localTestSliderC", localTestSliderC);
		o.addProperty("warehouseApiUrl", warehouseApiUrl);
		o.addProperty("warehouseLoginPassword", warehouseLoginPassword);
		o.addProperty("warehouseRequestTimeoutMs", warehouseRequestTimeoutMs);
		o.addProperty("warehousePollMs", warehousePollMs);
		o.addProperty("riptideEmpoweredKeywords", riptideEmpoweredKeywords);
			o.addProperty("phigrosSnapMs", phigrosSnapMs);
			o.addProperty("phigrosStripLagMs", phigrosStripLagMs);
			o.addProperty("phigrosSnapEase", phigrosSnapEase);
			o.addProperty("phigrosDragPxPerRow", phigrosDragPxPerRow);
			o.addProperty("phigrosFit", phigrosFit);
			o.addProperty("phigrosFontScale", phigrosFontScale);
			o.addProperty("phigrosFontBaseline", phigrosFontBaseline);
			o.addProperty("phigrosPresentMs", phigrosPresentMs);
			o.addProperty("phigrosExitMs", phigrosExitMs);
			o.addProperty("phigrosStaggerMs", phigrosStaggerMs);
			o.addProperty("phigrosListStaggerMs", phigrosListStaggerMs);
			o.addProperty("phigrosModeGlideMs", phigrosModeGlideMs);
			o.addProperty("phigrosModeSwapPx", phigrosModeSwapPx);
			o.addProperty("phigrosCardStepRows", phigrosCardStepRows);
			o.addProperty("waypointTeleportConfirm", waypointTeleportConfirm);
			
			o.addProperty("phigrosTransitionSound", phigrosTransitionSound);
			o.addProperty("phigrosFrameCapture", phigrosFrameCapture);
			o.addProperty("phigrosDepthParallax", phigrosDepthParallax);
		o.addProperty("phigrosSelectorUi", phigrosSelectorUi);
		o.addProperty("phigrosSceneWash", phigrosSceneWash);
			o.addProperty("whitespaceDepthEnhanced", whitespaceDepthEnhanced);
			o.addProperty("waypointFlightFullscreen", waypointFlightFullscreen);
			o.addProperty("masterOn", masterOn);
			o.addProperty("myTown", myTown);
			o.addProperty("townPreTeleport", townPreTeleport);
			o.addProperty("townWarningDaily", townWarningDaily);
			o.addProperty("tweakerooFakeSneakGuard", tweakerooFakeSneakGuard);
			o.addProperty("developerMode", developerMode);
		o.addProperty("launchIntegrityCheck", launchIntegrityCheck);
		o.addProperty("launchServerCheckNotice", launchServerCheckNotice);
		// 2026-12-19 起资源校验默认关。这个标记表示本配置已经按新默认值整理过;没有标记的老配置里存着的 true
		// 是当时的默认值、不是玩家打开的,读进来时关掉一次(见 load)。
		o.addProperty("launchIntegrityCheckDefaultOff", true);
			o.addProperty("riptideFireworkEnabled", riptideFireworkEnabled);
			o.addProperty("settingsHomeTab", settingsHomeTab);
			o.addProperty("maxPerType", maxPerType);
			o.addProperty("maxRadius", maxRadius);
		o.addProperty("refreshDistance", refreshDistance);
		 o.addProperty("hasTarget", hasTarget());
		if (hasTarget()) {
			o.addProperty("targetX", targetX);
			o.addProperty("targetY", targetY);
			o.addProperty("targetZ", targetZ);
			o.addProperty("targetName", targetName);
			o.addProperty("targetWaypointId", targetWaypointId);
			o.addProperty("targetTypeKey", targetTypeKey);
			o.addProperty("targetDimension", targetDimension);
		}
			var a = new com.google.gson.JsonArray();
			for (String t : enabledTypes) {
				a.add(t);
			}
			o.add("enabledTypes", a);
			var tipsArray = new com.google.gson.JsonArray();
			for (String tip : tips) {
				if (tip != null && !tip.isBlank()) tipsArray.add(tip);
			}
			o.add("tips", tipsArray);
			writeAtomically(settingsFile(), o.toString());
		} catch (IOException e) {
			System.err.println("[Oleda] failed to save settings: " + e.getMessage());
		}
	}

	/** 配置文本先写同目录的 .tmp 再原子替换：写到一半断电或崩溃，留下的要么是旧的完整文件，要么是新的完整文件。 */
	public static void writeAtomically(Path file, String text) throws IOException {
		synchronized (WRITE_LOCK) {
			Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(tmp, text, StandardCharsets.UTF_8);
			try {
				Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		}
	}

	private static final Object WRITE_LOCK = new Object();

	public void load() {
		try {
			if (!Files.exists(settingsFile())) {
				// Lite：不从旧目录迁移设置，从自己的默认值起步；但固定项在首次启动也必须成立。
				forceLitePolicy();
				return;
			}
			try (Reader r = Files.newBufferedReader(settingsFile(), StandardCharsets.UTF_8)) {
				JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
				loadOfflinePackage = o.has("loadOfflinePackage") ? o.get("loadOfflinePackage").getAsBoolean() : loadOfflinePackage;
			showConnectionLines = o.has("showConnectionLines") ? o.get("showConnectionLines").getAsBoolean() : showConnectionLines;
			followProjectileTracking = o.has("followProjectileTracking") ? o.get("followProjectileTracking").getAsBoolean() : followProjectileTracking;
			lineWidth = o.has("lineWidth") ? clampLineWidth(o.get("lineWidth").getAsFloat()) : lineWidth;
			lineSmoothing = o.has("lineSmoothing") ? clampLineSmoothing(o.get("lineSmoothing").getAsFloat()) : lineSmoothing;
			temporaryLineDurationMs = o.has("temporaryLineDurationMs") ? clampDuration(o.get("temporaryLineDurationMs").getAsLong()) : temporaryLineDurationMs;
			maxTemporaryLines = o.has("maxTemporaryLines") ? clampMaxTemporaryLines(o.get("maxTemporaryLines").getAsInt()) : maxTemporaryLines;
				fastArrivalEnabled = o.has("fastArrivalEnabled") ? o.get("fastArrivalEnabled").getAsBoolean() : fastArrivalEnabled;
				riptideFireworkFeatureEnabled = o.has("riptideFireworkFeatureEnabled")
						? o.get("riptideFireworkFeatureEnabled").getAsBoolean() : riptideFireworkFeatureEnabled;
				fastArrivalApiUrl = o.has("fastArrivalApiUrl") ? o.get("fastArrivalApiUrl").getAsString() : fastArrivalApiUrl;
				fastArrivalToken = o.has("fastArrivalToken") ? o.get("fastArrivalToken").getAsString() : fastArrivalToken;
				fastArrivalKid = o.has("fastArrivalKid") ? o.get("fastArrivalKid").getAsString() : fastArrivalKid;
				fastArrivalKeyEnc = o.has("fastArrivalKeyEnc") ? o.get("fastArrivalKeyEnc").getAsString() : fastArrivalKeyEnc;
				fastArrivalKeyOwnerUuid = o.has("fastArrivalKeyOwnerUuid")
						? o.get("fastArrivalKeyOwnerUuid").getAsString() : fastArrivalKeyOwnerUuid;
				fastArrivalKeyOwnerName = o.has("fastArrivalKeyOwnerName")
						? o.get("fastArrivalKeyOwnerName").getAsString() : fastArrivalKeyOwnerName;
				fastArrivalInterceptTp = o.has("fastArrivalInterceptTp") ? o.get("fastArrivalInterceptTp").getAsBoolean() : fastArrivalInterceptTp;
				xaeroTeleportIntercept = o.has("xaeroTeleportIntercept") ? o.get("xaeroTeleportIntercept").getAsBoolean() : xaeroTeleportIntercept;
				voxelmapTeleportIntercept = o.has("voxelmapTeleportIntercept") ? o.get("voxelmapTeleportIntercept").getAsBoolean() : voxelmapTeleportIntercept;
				fastArrivalAutoAccept = o.has("fastArrivalAutoAccept") ? o.get("fastArrivalAutoAccept").getAsBoolean() : fastArrivalAutoAccept;
				fastArrivalLocalRun = o.has("fastArrivalLocalRun") ? o.get("fastArrivalLocalRun").getAsBoolean() : fastArrivalLocalRun;
				fastArrivalAutoSelect = !o.has("fastArrivalAutoSelect") || o.get("fastArrivalAutoSelect").getAsBoolean();
			if (o.has("localFlightMode")) {
				localFlightMode = o.get("localFlightMode").getAsInt();
			} else {
				// 旧键兼容:以前只有「烟花飞行」是 true,其它档 false 即默认的自动。
				localFlightMode = o.has("localFireworkPreferred") && o.get("localFireworkPreferred").getAsBoolean()
						? cn.oleda.find.config.SettingModes.FLIGHT_FIREWORK
						: cn.oleda.find.config.SettingModes.FLIGHT_AUTO;
			}
				localSkipElytraEquip = o.has("localSkipElytraEquip") ? o.get("localSkipElytraEquip").getAsBoolean() : localSkipElytraEquip;
				localAutoRestock = o.has("localAutoRestock") ? o.get("localAutoRestock").getAsBoolean() : localAutoRestock;
				localFullscreenProgress = o.has("localFullscreenProgress") ? o.get("localFullscreenProgress").getAsBoolean() : localFullscreenProgress;
				localTridentVisual = o.has("localTridentVisual") ? o.get("localTridentVisual").getAsBoolean() : localTridentVisual;
				suppressTridentSoundsDuringFlight = o.has("suppressTridentSoundsDuringFlight")
						? o.get("suppressTridentSoundsDuringFlight").getAsBoolean()
						: suppressTridentSoundsDuringFlight;
				localWallpaperOnly = o.has("localWallpaperOnly") ? o.get("localWallpaperOnly").getAsBoolean() : localWallpaperOnly;
				localTransitionCamera = o.has("localTransitionCamera") ? o.get("localTransitionCamera").getAsBoolean() : localTransitionCamera;
				localGtaCamera = o.has("localGtaCamera") ? o.get("localGtaCamera").getAsBoolean() : localGtaCamera;
				flightVisualConfigured = o.has("flightVisualConfigured")
						? o.get("flightVisualConfigured").getAsBoolean() : true;
				flightVisualFirstUseNoticeShown = o.has("flightVisualFirstUseNoticeShown")
						? o.get("flightVisualFirstUseNoticeShown").getAsBoolean() : false;
				selectorUsageGuideElapsedMs = o.has("selectorUsageGuideElapsedMs")
						? Math.max(0L, Math.min(30_000L,
						o.get("selectorUsageGuideElapsedMs").getAsLong())) : 0L;
				selectorUsageGuidePending = o.has("selectorUsageGuidePending")
						&& o.get("selectorUsageGuidePending").getAsBoolean()
						&& selectorUsageGuideElapsedMs < 30_000L;
				localMaskDimLevel = o.has("localMaskDimLevel") ? clampInt(o.get("localMaskDimLevel").getAsInt(), 0, 2) : localMaskDimLevel;
				localTestSliderA = o.has("localTestSliderA") ? clampInt(o.get("localTestSliderA").getAsInt(), 0, 2) : localTestSliderA;
				localTestSliderB = o.has("localTestSliderB") ? clampInt(o.get("localTestSliderB").getAsInt(), 0, 2) : localTestSliderB;
				localTestSliderC = o.has("localTestSliderC") ? clampInt(o.get("localTestSliderC").getAsInt(), 0, 2) : localTestSliderC;
				warehouseApiUrl = o.has("warehouseApiUrl") ? o.get("warehouseApiUrl").getAsString() : warehouseApiUrl;
				warehouseLoginPassword = o.has("warehouseLoginPassword") ? o.get("warehouseLoginPassword").getAsString() : warehouseLoginPassword;
				warehouseRequestTimeoutMs = o.has("warehouseRequestTimeoutMs") ? clampInt(o.get("warehouseRequestTimeoutMs").getAsInt(), 3000, 60000) : warehouseRequestTimeoutMs;
				warehousePollMs = o.has("warehousePollMs") ? clampInt(o.get("warehousePollMs").getAsInt(), 1000, 30000) : warehousePollMs;
				riptideEmpoweredKeywords = o.has("riptideEmpoweredKeywords") ? o.get("riptideEmpoweredKeywords").getAsString() : riptideEmpoweredKeywords;
				phigrosSnapMs = o.has("phigrosSnapMs") ? o.get("phigrosSnapMs").getAsInt() : phigrosSnapMs;
				phigrosStripLagMs = o.has("phigrosStripLagMs") ? o.get("phigrosStripLagMs").getAsInt() : phigrosStripLagMs;
				phigrosSnapEase = o.has("phigrosSnapEase") ? o.get("phigrosSnapEase").getAsString() : phigrosSnapEase;
				phigrosDragPxPerRow = o.has("phigrosDragPxPerRow") ? o.get("phigrosDragPxPerRow").getAsFloat() : phigrosDragPxPerRow;
				phigrosFit = o.has("phigrosFit") ? o.get("phigrosFit").getAsString() : phigrosFit;
				phigrosFontScale = o.has("phigrosFontScale") ? o.get("phigrosFontScale").getAsFloat() : phigrosFontScale;
				phigrosFontBaseline = o.has("phigrosFontBaseline") ? o.get("phigrosFontBaseline").getAsFloat() : phigrosFontBaseline;
				phigrosPresentMs = o.has("phigrosPresentMs") ? o.get("phigrosPresentMs").getAsInt() : phigrosPresentMs;
				phigrosExitMs = o.has("phigrosExitMs") ? o.get("phigrosExitMs").getAsInt() : phigrosExitMs;
				phigrosStaggerMs = o.has("phigrosStaggerMs") ? o.get("phigrosStaggerMs").getAsInt() : phigrosStaggerMs;
				phigrosListStaggerMs = o.has("phigrosListStaggerMs") ? o.get("phigrosListStaggerMs").getAsInt() : phigrosListStaggerMs;
				phigrosModeGlideMs = o.has("phigrosModeGlideMs") ? o.get("phigrosModeGlideMs").getAsInt() : phigrosModeGlideMs;
				phigrosModeSwapPx = o.has("phigrosModeSwapPx") ? o.get("phigrosModeSwapPx").getAsFloat() : phigrosModeSwapPx;
				phigrosCardStepRows = o.has("phigrosCardStepRows") ? o.get("phigrosCardStepRows").getAsFloat() : phigrosCardStepRows;
				waypointTeleportConfirm = o.has("waypointTeleportConfirm") ? o.get("waypointTeleportConfirm").getAsBoolean() : waypointTeleportConfirm;
				// Keep the previous persisted names as one-time compatibility aliases for existing settings.
				phigrosTransitionSound = o.has("phigrosTransitionSound")
						? o.get("phigrosTransitionSound").getAsBoolean()
						: (o.has("tssMenuSound") ? o.get("tssMenuSound").getAsBoolean() : phigrosTransitionSound);
				phigrosFrameCapture = o.has("phigrosFrameCapture")
						? o.get("phigrosFrameCapture").getAsBoolean()
						: (o.has("tssMenuFrameCapture") ? o.get("tssMenuFrameCapture").getAsBoolean() : phigrosFrameCapture);
				phigrosDepthParallax = o.has("phigrosDepthParallax") ? o.get("phigrosDepthParallax").getAsBoolean() : phigrosDepthParallax;
				phigrosSelectorUi = o.has("phigrosSelectorUi") ? o.get("phigrosSelectorUi").getAsInt() : phigrosSelectorUi;
				phigrosSceneWash = o.has("phigrosSceneWash") ? o.get("phigrosSceneWash").getAsBoolean() : phigrosSceneWash;
				whitespaceDepthEnhanced = o.has("whitespaceDepthEnhanced") ? o.get("whitespaceDepthEnhanced").getAsBoolean() : whitespaceDepthEnhanced;
				waypointFlightFullscreen = o.has("waypointFlightFullscreen") ? o.get("waypointFlightFullscreen").getAsBoolean() : waypointFlightFullscreen;
				masterOn = o.has("masterOn") ? o.get("masterOn").getAsBoolean() : masterOn;
			myTown = o.has("myTown") && o.get("myTown").isJsonPrimitive() ? o.get("myTown").getAsString() : myTown;
			townPreTeleport = o.has("townPreTeleport") ? o.get("townPreTeleport").getAsBoolean() : townPreTeleport;
			townWarningDaily = o.has("townWarningDaily") ? o.get("townWarningDaily").getAsBoolean() : townWarningDaily;
				tweakerooFakeSneakGuard = o.has("tweakerooFakeSneakGuard")
						? o.get("tweakerooFakeSneakGuard").getAsBoolean() : tweakerooFakeSneakGuard;
				developerMode = o.has("developerMode") ? o.get("developerMode").getAsBoolean() : developerMode;
		launchIntegrityCheck = o.has("launchIntegrityCheck") ? o.get("launchIntegrityCheck").getAsBoolean() : launchIntegrityCheck;
		launchServerCheckNotice = o.has("launchServerCheckNotice") ? o.get("launchServerCheckNotice").getAsBoolean() : launchServerCheckNotice;
		// 2026-12-19 主人:「资源校验以后默认关闭除非设置内高级内打开开关」。在这之前存盘的配置里,这个值是当时的默认值 true,
		// 不是玩家自己打开的:没有标记的老配置第一次读进来时关掉一次,之后只认玩家在设置里的选择。
		if (!o.has("launchIntegrityCheckDefaultOff")) launchIntegrityCheck = false;
				riptideFireworkEnabled = o.has("riptideFireworkEnabled")
						? o.get("riptideFireworkEnabled").getAsBoolean() : false;
				settingsHomeTab = o.has("settingsHomeTab") && o.get("settingsHomeTab").isJsonPrimitive()
						? o.get("settingsHomeTab").getAsString() : settingsHomeTab;
				maxPerType = o.has("maxPerType") ? o.get("maxPerType").getAsInt() : maxPerType;
				maxRadius = o.has("maxRadius") ? o.get("maxRadius").getAsInt() : maxRadius;
				refreshDistance = o.has("refreshDistance") ? o.get("refreshDistance").getAsInt() : refreshDistance;
				hasTarget = o.has("hasTarget") && o.get("hasTarget").getAsBoolean();
				if (hasTarget) {
					targetX = o.has("targetX") ? o.get("targetX").getAsInt() : 0;
					targetY = o.has("targetY") ? o.get("targetY").getAsInt() : 64;
					targetZ = o.has("targetZ") ? o.get("targetZ").getAsInt() : 0;
					targetName = o.has("targetName") ? o.get("targetName").getAsString() : "目标";
					targetWaypointId = o.has("targetWaypointId") ? o.get("targetWaypointId").getAsString() : "target";
					targetTypeKey = o.has("targetTypeKey") ? o.get("targetTypeKey").getAsString() : "";
					targetDimension = o.has("targetDimension") ? o.get("targetDimension").getAsString() : "";
				}
				enabledTypes.clear();
				if (o.has("enabledTypes")) {
					for (var el : o.getAsJsonArray("enabledTypes")) {
						enabledTypes.add(el.getAsString());
					}
				}
				tips.clear();
				if (o.has("tips") && o.get("tips").isJsonArray()) {
					for (var el : o.getAsJsonArray("tips")) {
						if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) continue;
						String tip = el.getAsString();
							if (!tip.isBlank()) tips.add(tip);
					}
				}
				// Only the untouched one-tip default migrates; custom lists stay intact.
				if (tips.isEmpty() || tips.equals(List.of("Tips:可乐猫是猫"))) {
					tips.clear();
					tips.addAll(DEFAULT_TIPS);
				}
			}
			normalizeFastArrival();
			normalizePhigrosOptions();
		} catch (IOException e) {
			System.err.println("[Oleda] failed to load settings: " + e.getMessage());
		}
	}

	public void normalizeLineOptions() {
		lineWidth = clampLineWidth(lineWidth);
		lineSmoothing = clampLineSmoothing(lineSmoothing);
		temporaryLineDurationMs = clampDuration(temporaryLineDurationMs);
		maxTemporaryLines = clampMaxTemporaryLines(maxTemporaryLines);
	}

	/** 选曲界面参数的合法区间收紧（配置文件手改过也要能救回来）。 */
	public void normalizePhigrosOptions() {
		phigrosSnapMs = clampInt(phigrosSnapMs, 0, 3000);
		phigrosStripLagMs = clampInt(phigrosStripLagMs, 0, 5000);
		phigrosDragPxPerRow = Math.max(20f, Math.min(2000f, phigrosDragPxPerRow));
		if (phigrosSnapEase == null || phigrosSnapEase.isBlank()) phigrosSnapEase = "outQuint";
		phigrosFontScale = Math.max(0.2f, Math.min(5f, phigrosFontScale));
		phigrosFontBaseline = Math.max(-8f, Math.min(8f, phigrosFontBaseline));
		phigrosPresentMs = clampInt(phigrosPresentMs, 0, 3000);
		phigrosExitMs = clampInt(phigrosExitMs, 0, 3000);
		phigrosStaggerMs = clampInt(phigrosStaggerMs, 0, 1000);
		phigrosListStaggerMs = clampInt(phigrosListStaggerMs, 0, 3000);
		// 缓冲区不能为负；fadePx 允许为 0（转满切换点立即退出）
		phigrosModeGlideMs = clampInt(phigrosModeGlideMs, 1, 500);
		phigrosModeSwapPx = Math.max(0f, Math.min(2000f, phigrosModeSwapPx));
		// 1 是每首歌推一行(几乎不推)，8 是每首歌推八个窗口高(荒谬)；出界就拉回默认的 5.13
		if (!(phigrosCardStepRows >= 1f && phigrosCardStepRows <= 8f)) phigrosCardStepRows = 5.13f;
		phigrosSelectorUi = cn.oleda.find.config.SettingModes.selectorUi(this);
		if (phigrosFit == null) phigrosFit = "contain";
		String f = phigrosFit.trim().toLowerCase(java.util.Locale.ROOT);
		if (!"contain".equals(f) && !"cover".equals(f) && !"stretch".equals(f)) f = "contain";
		phigrosFit = f;
	}

	public void normalizeFastArrival() {
		localFlightMode = cn.oleda.find.config.SettingModes.flightMode(this);
		forceLitePolicy();
		if (fastArrivalApiUrl == null || fastArrivalApiUrl.isBlank()
				|| "http://127.0.0.1:3011".equals(fastArrivalApiUrl.trim())) {
			// 空值与旧版默认值(3011 直连)一律迁到公网 /api:3011 已从公网收回,老配置不迁移会永远打不通。
			fastArrivalApiUrl = "https://edge.olela.online/api";
		} else {
			fastArrivalApiUrl = fastArrivalApiUrl.trim().replaceAll("/+$", "");
			// 2026-09-19:实测有用户把基址写成"https://www.olela.online"(缺 /api)——所有端点都拼在其后,
			// 缺段会永远 404,用户侧表现为"注册不上/指令没反应/数据不加载"。官方域名自动补全(自定义地址不动)。
			String lower = fastArrivalApiUrl.toLowerCase(java.util.Locale.ROOT);
			if (lower.equals("https://www.olela.online") || lower.equals("http://www.olela.online")) {
				fastArrivalApiUrl = fastArrivalApiUrl + "/api";
			}
			// 2026-09-25:入口从 Cloudflare 橙云迁到香港节点直连(实测延迟 5.3 倍、吞吐约 10 倍)。
			// 老默认地址自动迁移,玩家更新后无需手动改配置;两个 domain 都仍可用,想切回去手改即可。
			if ("https://www.olela.online/api".equals(fastArrivalApiUrl)) {
				fastArrivalApiUrl = "https://edge.olela.online/api";
			}
		}
		if (fastArrivalToken == null) {
			fastArrivalToken = "";
		} else {
			fastArrivalToken = fastArrivalToken.trim();
		}
		if (warehouseApiUrl == null) warehouseApiUrl = "";
		warehouseApiUrl = warehouseApiUrl.trim();
		if (warehouseLoginPassword == null) warehouseLoginPassword = "";
		warehouseLoginPassword = warehouseLoginPassword.trim();
		warehouseRequestTimeoutMs = clampInt(warehouseRequestTimeoutMs, 3000, 60000);
		warehousePollMs = clampInt(warehousePollMs, 1000, 30000);
		if (riptideEmpoweredKeywords == null) riptideEmpoweredKeywords = "激流强化";
	}

	/**
	 * Lite 的固定项，读取、保存、使用前都会重申，所以旧设置文件或手改的值都改不回来：
	 * bot 飞行不开放（用户 2026-12-21：「把mod内的bot飞行保留但禁用，先不进行开放」），代码留在包里，
	 * 服务开关固定关、到达方式固定本地飞行，装备不齐时由本地流程报原因；
	 * 飞行画面只有 GTA 转场这一种（用户 2026-12-21）。
	 */
	private void forceLitePolicy() {
		fastArrivalEnabled = false;
		fastArrivalAutoSelect = false;
		fastArrivalLocalRun = true;
		forceGtaVisual();
	}

	private void forceGtaVisual() {
		localFullscreenProgress = true;
		localTransitionCamera = true;
		localGtaCamera = true;
		waypointFlightFullscreen = false;
		flightVisualConfigured = true;
		flightVisualFirstUseNoticeShown = true;
	}

	private static int clampInt(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	private static float clampLineWidth(float value) {
		return Float.isFinite(value) ? Math.max(1.0f, Math.min(16.0f, value)) : 2.0f;
	}

	private static float clampLineSmoothing(float value) {
		return Float.isFinite(value) ? Math.max(0.0f, Math.min(1.0f, value)) : 0.35f;
	}

	private static long clampDuration(long value) {
		return Math.max(1000L, Math.min(30000L, value));
	}

	private static int clampMaxTemporaryLines(int value) {
		return Math.max(1, Math.min(32, value));
	}
}
