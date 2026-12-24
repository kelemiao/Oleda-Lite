package cn.oleda.find.localflight;

import cn.oleda.find.FastArrivalHud;
import cn.oleda.find.compat.HudHide;
import com.mojang.blaze3d.platform.InputConstants;
import cn.oleda.find.OledaFind;
import cn.oleda.find.cinematic.FlightCameraDirector;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;

/**
 * 飞行遮罩(〇.9.18 改版):从起飞点火到落地全程覆盖,底图+半透明黑幕+淡入淡出。
 * - 时机:进入 ALIGN(对准完成)淡入;落地(到达/中止落地/复位)淡出;
 *   巡航/降落全程保持覆盖(〇.9.14 只盖起飞,用户要求全程);
 * - 视觉:底层全屏底图(〇.9.19 起每次起飞随机挑一张,见 WallpaperService;按窗口
 *   等比铺满),上面叠一层半透明黑(alpha 0.62 峰值),随淡入淡出整体渐变;
 *   右上角进度面板始终全亮;
 * - 交互:遮罩期间所有按键被吞,仅 ESC(开游戏菜单)与连续三次空格+E(立即中断飞行);
 * - 自动退出:落地事件由管理器调 requestHide(),遮罩播完淡出动画后自关(setScreen(null)
 *   延迟到 alpha 归零,避免生硬闪断)。
 *
 * 实现注记:Screen 打开时原版自动屏蔽世界按键,飞行 tick 走 END_CLIENT_TICK 不受界面
 * 影响;不调 super.render 避开菜单背景与模糊。淡入淡出在 render 里按时间推进(每帧),
 * 不依赖 tick。blit 末位 int color=ARGB tint(bytecode 实证,默认 -1),这里不 tint。
 *
 * 运镜模式(〇.9.24,个性化"启用地点切换式镜头"):起飞/巡航/降落全程零模糊接口调用
 * (与 GrandTeleport 原版一致:它连 Screen 都不开,遮罩走 HUD 层,鼠标都不释放);
 * 定格巡航显示 CPU 预模糊的冻结照片(装配时降采样+box 模糊一次,巡航每帧零后处理；
 * 与 MC 背景模糊选项无关,见 renderBlurredBackground 空实现)。捕捉窗内藏遮罩+藏 HUD,
 * 保证照片是纯游戏世界渲染；照片上屏带 400ms 交叉淡化,无缝切换。到达走压黑→切机位→下推→淡出。
 * requestHide 从淡出起点播(防关闭弹亮)。
 */
public final class TakeoffMask extends Screen {
	/** 淡入/淡出时长(ms)。 */
	private static final long FADE_MS = 600;
	/** 进度条出现时长(ms):黑透之后才起,按这个时长渐显(用户口径 2026-09-26「先黑屏,再渐显」)。 */
	private static final long BAR_FADE_MS = 500;
	/** 到达压黑时长(ms):1200ms 内缓慢压到不透明(切机位盖在下面)。 */
	private static final long OPAQUE_MS = 1200;
	/** 去黑时长(ms):越过动画高度后黑幕渐显到完全透明(镜头动画同此瞬间启动)。 */
	private static final long UNOPAQUE_MS = 600;
	/** 重新压暗时长(ms):定格装配后黑幕从透明渐显到 PEAK_ALPHA 压暗模糊地图。 */
	private static final long REDARKEN_MS = 800;
	/** 锁定段霜化/文字慢显时长(ms):模糊层与加载文字低速渐显。 */
	private static final long LOCK_FADE_MS = 1500;
	/** 进度 UI 出现门限(按黑幕进度渐入,避免生硬弹出;仅非运镜路径用)。 */
	private static final float PROGRESS_IN_THRESHOLD = 0.4f;
	/** 峰值黑幕不透明度(0..1):半透明,底图与进度面板可见。 */
	private static final float PEAK_ALPHA = 0.62f;
	/** 本遮罩用的随机壁纸(首次需要时才解码;null=没有可用壁纸,只画黑幕)。 */
	private WallpaperService.Wallpaper wall;
	/** 壁纸是否已解析(惰性:运镜流程从不画壁纸,就不该付解码 8MB PNG 的代价)。 */
	private boolean wallResolved;

	private static final TakeoffAbortChord ABORT_CHORD = new TakeoffAbortChord(3);
	private static final TakeoffExitHint FORCE_EXIT_HINT = new TakeoffExitHint();
	private static final String FORCE_EXIT_HINT_TEXT = "连续按跳跃键+背包键三次可强制退出飞行";
	/** 淡入起点(0=未开始,render 首帧写入);淡出起点;淡出起始透明度(防关闭弹亮)。 */
	private long fadeInAt;
	private long fadeOutAt;
	private float fadeOutFrom = 1f;
	/** 到达压黑模式(〇.9.24):按 opaqueMs 压到不透明,切机位盖在下面;淡出时 wasOpaque 防壁纸闪现。 */
	private boolean opaque;
	private int renderedBlackAlpha;
	private long opaqueAt;
	private boolean wasOpaque;
	/** 本次压黑的时长(ms):起飞快黑(TAKEOFF_BLACKOUT_MS)/到达慢黑(OPAQUE_MS)。 */
	private long opaqueMs = OPAQUE_MS;
	/** 去黑起点(ms,-1=未去黑):黑幕从 1.0 连续降到 0。 */
	private long unopaqueAt = -1;
	/** 重新压暗起点(ms,-1=未开始):黑幕从 0 连续升到 PEAK_ALPHA。 */
	private long redarkenAt = -1;
	/** 淡出动画播完后真正关闭界面。 */
	private boolean closing;
	/** 起飞黑屏期 loading 的渐显起点(ms,-1=未开始)。 */
	private long blackoutLoadingAt = -1;
	/** 抬起镜头动画开始时刻(ms,-1=未开始):loading 从这一刻渐隐。 */
	private long cineStartAt = -1;
	/**
	 * 遮罩**还没上场**时收到的压黑请求(时长 / 起点)。实例出生时据此直接进压黑相位,
	 * 见构造器 —— 「点击传送」那一刻遮罩往往还没接管(点位选择界面正在播退场),
	 * 但黑屏渐显必须从那一刻就开始计时,否则上屏时会退回透明重来一次(世界闪一下)。
	 */
	private static long pendingBlackoutMs = 0;
	private static long pendingBlackoutAt = 0;

	/** 本趟飞行的遮罩实例。被别的界面(ESC 暂停菜单)顶掉后,用它**原样**恢复,见 restoreScreen。 */
	private static TakeoffMask live;

	private TakeoffMask() {
		super(Component.literal("本地飞行"));
		live = this;
		// 遮罩还没上场时收到的压黑请求(点位选择界面正播退场 / 快捷面板刚关):
		// 出生即进压黑相位,起点取**请求那一刻**,于是「点击 → 黑屏渐显」这一段在遮罩上屏之前
		// 就已经在走时钟;上屏时黑度是按真实经过时间算出来的,不会从透明重新淡入(也就不闪世界)。
		if (pendingBlackoutMs > 0) {
			opaque = true;
			wasOpaque = true;
			loadingOnly = false;
			opaqueMs = pendingBlackoutMs;
			opaqueAt = pendingBlackoutAt;
			pendingBlackoutMs = 0;
		}
	}

	/**
	 * 玩家手动关罩(空格+E)。置位后**本趟飞行不再自动回补遮罩**。
	 *
	 * <p>2026-09-26 踩坑：为了修「传送后遮罩凭空消失」，LocalFlightManager 加了「每 tick 强制回补」，
	 * 结果把玩家自己的退出通道也一起堵死了 —— ESC 关罩后下一 tick 就被重新设回来，
	 * 暂停菜单根本弹不出来，空格+E 也退不掉。退出必须优先于「保证遮罩在场」。
	 */
	private static volatile boolean manuallyDismissed = false;

	/** 手动关罩:置「不再回补」并立即关闭(空格+E 用)。 */
	public static void dismiss() {
		manuallyDismissed = true;
		hide();
	}

	/**
	 * 新的一趟开始:清掉「玩家手动关罩」的置位。由 {@link LocalFlightManager#start} 调用。
	 *
	 * <p>置位**只**能在这里清。曾经放在 {@link #show()} 里,而 show() 在飞行途中也会被调
	 * (进 ALIGN / 逼近 / 到达),于是玩家按下空格+E 之后,飞到对准点遮罩又自己回来了
	 * (而且是新建实例 → 从透明重新淡入 → 世界先露一下再黑)——用户口径「强制退出」不该这样。
	 */
	public static void beginFlight() {
		manuallyDismissed = false;
		FORCE_EXIT_HINT.reset();
		ABORT_CHORD.reset();
		// 壁纸要到起飞那一刻才画:现在就在后台把下一张解码好,起飞时主线程不用再解码(A12)
		if (wallpaperPath()) {
			cn.oleda.find.FindConfig cfg = OledaFind.config();
			WallpaperService.prefetch(cfg != null && cfg.localWallpaperOnly);
		}
		// 下单这一刻就把 HUD 那份进度 UI 压黑(用户口径 2026-09-26「黑屏那一瞬间为什么进度条已经加载了」)。
		//
		// 根因不在遮罩里:遮罩自己那段(压黑期 barT=0)是对的。问题在**遮罩还没上屏**的那 ~310ms
		// (点位选择界面正在播退场,start() 特意不抢屏)—— 那段时间 mc.gui.screen() 是选择界面,
		// FastArrivalHud 的本地飞行分支(见 FastArrivalHud.render)于是照常画,而它用的亮度是
		// 静态的 maskTextFade,默认就是 1f,且只有遮罩会写它 → 整套进度 UI(通栏+进度条+loading 扫光)
		// 从点击那一刻起就在满亮度显示。等遮罩接手时已是「黑屏一起、进度条早就亮着」。
		//
		// 置 0 之后这段只画 alpha=0 的方片;遮罩一接手就由它按相位写回真值(黑透后才渐显)。
		// 遮罩功能关着(isEnabled()==false)时不动 —— 那种情况下这条进度条本来就得正常显示。
		if (isEnabled()) {
			FastArrivalHud.maskTextFade = 0f;
			FastArrivalHud.maskLoadingOnly = false;
			// 下单这一刻就压到全黑,并且**一直保持到起飞** —— 传送、寻路、对准、点火、爬升
			// 全程只在全黑上留一枚右下角 Loading(用户口径 2026-09-26)。
			//
			// ⚠ 这里**不分纯遮罩/运镜**:运镜模式原先不压黑,靠 tickAlign 对准完才压 ——
			// 于是「点位界面下单 + GTA 动画」这条路上,传送落地到对准之间黑度只有 0.62、
			// 而运镜模式又不画壁纸 ⇒ 世界直接透出来(用户口径 2026-09-26「点位选择界面下的单、
			// 用 gta 动画模式,会出现和进度条模式一样的黑色遮罩丢失」)。
			// 运镜那条路的对准压黑本来就会按「此刻真实黑度」回填起点,已经是全黑时它是空操作,不冲突。
			requestTakeoffBlackout(ENTRY_BLACKOUT_MS);
		}
	}

	/** Arm the one-shot hint only after the screen is actually black enough to be a loading screen. */
	private static void armForceExitHint(long now, int blackAlpha) {
		if (LocalFlightManager.isPreTakeoff() && blackAlpha >= 200) FORCE_EXIT_HINT.arm(now);
	}

	/** Draws the force-exit hint in the status row, then returns to the current flight status. */
	private void drawBlackoutStatus(GuiGraphicsExtractor graphics, int sw, int sh, boolean badgeStyle,
			float statusFade, long now, int blackAlpha) {
		if (this.minecraft == null) return;
		float hintFade = FORCE_EXIT_HINT.alpha(now);
		if (hintFade <= 0.02f && blackAlpha < 200) return;
		String text = hintFade > 0.02f ? FORCE_EXIT_HINT_TEXT : LocalFlightManager.statusLine();
		float fade = hintFade > 0.02f ? hintFade : statusFade;
		if (text == null || text.isBlank() || fade <= 0.02f) return;
		int y = badgeStyle ? sh - 28 - this.minecraft.font.lineHeight * 2 : sh - 21;
		int color = ((int) (fade * 255f) << 24) | 0xB8B8B8;
		int x = sw - 12 - cn.oleda.find.HudText.width(this.minecraft.font, text);
		cn.oleda.find.HudText.draw(graphics, this.minecraft.font, text, x, y, color, true);
	}

	/**
	 * 纯遮罩模式的「切换点」时刻(ms,0 = 还没到)。
	 *
	 * <p>用户口径 2026-09-26(第二版,更细):「先黑色遮罩不透明,**不透明后背景加载到黑色遮罩
	 * 图层后面**;当到时机切换到进度条界面时,**黑色遮罩渐隐到目标透明度,然后进度条和文字渐显**」。
	 * 所以是四步,不是一步:
	 * <ol>
	 *   <li>起飞前 —— 全黑 + 右下角 loading,背景一个字都不画;</li>
	 *   <li>起飞那一刻 —— 壁纸**以满不透明**铺到黑幕**后面**(此刻还全黑盖着,看不见);</li>
	 *   <li>黑幕从 1.0 渐隐到压暗档({@link #UNOPAQUE_MS} 600ms)—— 壁纸随之透出来;</li>
	 *   <li>渐隐跑完,进度条与文字才开始按 {@link #BAR_FADE_MS} 渐显。</li>
	 * </ol>
	 *
	 * <p>关键区别:壁纸**不跟着渐显**(它是「先就位、再被揭开」),只有进度条和文字才是渐显的。
	 */
	private long switchAtMs;

	/** 是否已经过了切换点(起飞那一刻);过了就把时刻记下来当锚点。 */
	private boolean pastSwitch(long now) {
		if (LocalFlightManager.isPreTakeoff()) return false;
		if (switchAtMs <= 0) switchAtMs = now;
		return true;
	}

	/** 遮罩功能是否开着(两个开关任一,或点位飞行强制全屏进度条)。压黑等待据此判断值不值得等。 */
	public static boolean isEnabled() {
		cn.oleda.find.FindConfig cfg = OledaFind.config();
		return cfg != null && (cfg.localFullscreenProgress || cfg.localTransitionCamera
				|| LocalFlightManager.waypointFullscreenForced());
	}

	/**
	 * 纯遮罩模式(= 非运镜):起飞前一律全黑 + 右下角一枚 Loading,起飞后才渐显壁纸与进度条。
	 *
	 * <p>用户口径 2026-09-26:「我要的是先黑色遮罩渐显到不透明,右下角只有 loading 标识,
	 * 不透明后传送寻路并对准起飞后渐显切换至全屏遮罩加壁纸和进度条」。
	 * 运镜模式(GTA)不走这条 —— 那边是黑屏 → 定格照片 → 进度条,已经是对的。
	 *
	 * <p>判据与 render 里的 {@code cineMode} 必须**同一个式子**,否则会出现
	 * 「以为在纯遮罩模式、其实走了运镜渲染」这种两套逻辑打架的错位。
	 */
	public static boolean pureMaskMode() {
		cn.oleda.find.FindConfig cfg = OledaFind.config();
		return !(cfg != null && cfg.localTransitionCamera && !LocalFlightManager.waypointFullscreenForced());
	}

	/** 起飞前那层黑压多久(ms):下单即开始渐显,到起飞为止一直保持不透明。 */
	public static final long ENTRY_BLACKOUT_MS = 240L;

	/** 显示遮罩并淡入(新的一趟)。遮罩不在屏上、且玩家没有手动关罩时才会新建实例。 */
	public static void show() {
		show(false);
	}

	/**
	 * 显示遮罩并淡入(新的一趟)。遮罩不在屏上、且玩家没有手动关罩时才会新建实例。
	 *
	 * @param sentFromChatBar 这一趟是玩家在聊天栏里敲命令下的单:命令正跑在这条聊天栏自己的发送流程里,
	 *                        接管时顶掉的就是它,方法体里据此替原版丢掉那条命令的聊天草稿。
	 */
	public static void show(boolean sentFromChatBar) {
		if (!isEnabled() || manuallyDismissed) return;
		Minecraft mc = Minecraft.getInstance();
		// 玩家正开着 ESC 暂停菜单:那是他自己要的界面,不能抢(按空格+E 之后又开菜单就是这种情况)
		if (mc.gui.screen() instanceof PauseScreen) return;
		if (!(mc.gui.screen() instanceof TakeoffMask)) {
			// 2026-12-20(测试反馈「用xtp发送指令之后 聊天栏内会保留上次xtp的命令」):聊天栏里敲命令下的单,这一下换屏
			// 发生在原版把它标成「已发送」之前 —— 原版(1.21.11 / 26.x)把被顶掉的聊天界面当成「被打断」,会把输入框里的
			// 命令存成聊天草稿,下次打开聊天栏又填回去。原版自己发完命令是会丢掉草稿的,这里替它丢掉。只在顶掉的确实是
			// 这条命令所在的聊天栏时才丢:飞行途中(补给段等)玩家正在打字的聊天栏被接管,仍按原版「被打断」留草稿。
			boolean fromChat = sentFromChatBar && mc.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen;
			mc.gui.setScreen(live != null && !live.closing ? live : new TakeoffMask());
			if (fromChat) mc.gui.hud.getChat().discardDraft();
		}
	}

	/**
	 * **原样**恢复到屏幕上:飞行途中遮罩被别的界面(ESC 暂停菜单)顶掉后回补。
	 *
	 * <p>与 {@link #show()} 的关键区别:这里**复用同一个实例**,所以淡入/压黑/去黑/重新压暗
	 * 这些相位一个都不丢 —— 盖回来就是原来的黑度,一帧都不闪。而 show() 是 new 一个新实例
	 * (fadeInAt=0 → 头几帧全透明 → 世界露出来),只该用于「一趟飞行刚开始,该渐显」。
	 *
	 * <p>2026-09-26 根因:之前这里走的是一条「new 一个新实例 + 把 fadeInAt 回拨一个 FADE_MS」
	 * 的补丁,相位全丢,于是传送瞬间一被顶掉,回补就闪一下。现在改回复用实例。
	 *
	 * <p>只在**没有任何界面**(mc.gui.screen() == null,即玩家自己关掉了暂停菜单)时接管,
	 * 绝不抢地图 / 背包 / 确认框。
	 */
	public static void restoreScreen() {
		Minecraft mc = Minecraft.getInstance();
		Screen restored = screenForTransition(mc.gui.screen(), false);
		if (restored != mc.gui.screen()) mc.gui.setScreen(restored);
	}

	/**
	 * Select the same live phase at setScreen HEAD, before vanilla init or setScreenAndShow's
	 * synchronous render. AFTER_INIT misses null transitions and re-enters the outer init.
	 * Only null and terrain-loading requests qualify; dialogs, death and disconnect screens
	 * keep their original transitions. The teardown flag also preserves vanilla's null guard.
	 */
	public static Screen screenForTransition(Screen requested, boolean tearingDown) {
		if (requested != null && !(requested instanceof net.minecraft.client.gui.screens.LevelLoadingScreen)) {
			return requested;
		}
		Minecraft mc = Minecraft.getInstance();
		boolean allowed = !tearingDown && live != null && !live.closing && !manuallyDismissed
				&& LocalFlightManager.maskShouldBeUp() && isEnabled()
				&& mc != null && mc.player != null && mc.level != null && !mc.player.isDeadOrDying()
				&& mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
		return TakeoffMaskContinuity.select(requested, (Screen) live,
				requested instanceof net.minecraft.client.gui.screens.LevelLoadingScreen, allowed);
	}

	/** 压黑:1200ms 内缓慢压到不透明(回归切机位盖在下面);遮罩不可见时无操作。 */
	public static void requestOpaque() {
		requestOpaque(OPAQUE_MS, false);
	}

	/** 起飞压黑:对准完成后快速压到全黑,黑下点火。 */
	public static void requestTakeoffBlackout(long durationMs) {
		requestOpaque(durationMs, false);
	}

	/** 到达压黑:压到不透明期间组件渐隐只留 loading(loading 此时不渐隐)。 */
	public static void requestOpaqueArrival() {
		requestOpaque(OPAQUE_MS, true);
	}

	/**
	 * 压黑(指定时长与是否只留 loading)。起点按**此刻真实黑度**回填,所以从淡入中/
	 * 去黑中/重新压暗中/已全黑任何状态切过来都连续。
	 * 关键:回填的是"相位透明度 × 峰值系数"后的**实际黑度**,不是裸相位值——
	 * 巡航段相位已是 1.0 但峰值系数只有 0.62,若按相位回填,到达压黑会从 62% 一帧跳到
	 * 100%(旧版按 fadeInAt 推算更糟:算成"早已黑透",1200ms 缓压被整个绕过)。
	 */
	/** 当前峰值系数(render 与此处的回填必须同一口径,否则压黑/去黑切换会单帧跳变)。 */
	private float peakMul() {
		// 压黑/揭示/去黑期间按真值 0..1 走;只有"巡航压暗"用半透明峰值
		return (revealing || opaque || unopaqueAt > 0) ? 1f : PEAK_ALPHA * dimFactor();
	}

	/**
	 * 该把这次相位请求打到哪个实例上。
	 *
	 * <p>优先当前屏幕上的那个;否则退回 {@link #live} —— 玩家可能正开着 ESC 暂停菜单
	 * (遮罩被它顶掉了),但**相位请求不能因此丢掉**:落地那一下的 requestOpaqueArrival
	 * 丢掉的话,arrivalBlackReady() 永远等不到 isOpaque(),900ms 后镜头就从起飞点硬切到目的地,
	 * 玩家正看着这段瞬移。打到 live 上,关掉菜单回补时黑度就是对的。
	 *
	 * <p>实例也不存在(遮罩还没上场)时返回 null,由调用方记成 pending。
	 */
	private static TakeoffMask phaseTarget() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui.screen() instanceof TakeoffMask onScreen) return onScreen;
		return live != null && !live.closing ? live : null;
	}

	private static void requestOpaque(long durationMs, boolean loadingOnly) {
		TakeoffMask mask = phaseTarget();
		if (mask != null) {
			long now = System.currentTimeMillis();
			float cur = mask.currentAlpha(now) * mask.peakMul(); // 切换前的真实黑度
			mask.opaque = true;
			mask.wasOpaque = true;
			mask.loadingOnly = loadingOnly;
			mask.unopaqueAt = -1;
			mask.unopaqueFloor = 0f;
			mask.redarkenAt = -1;
			// 黑透时刻是**每次压黑各自**的:一趟飞行可能压好几次黑(传送 → 对准起飞 → 到达),
			// 不重算的话第二次压黑的 barT 会拿上一次的时刻直接算成 1(进度条在压黑第一帧就满亮)。
			mask.blackoutDoneAt = -1;
			mask.opaqueMs = Math.max(1L, durationMs);
			mask.opaqueAt = now - (long) (cur * mask.opaqueMs);
		} else {
			// 遮罩还没上屏(点位选择界面正播退场 / 快捷面板刚关):记下请求,
			// 实例出生时直接进压黑相位(见构造器)——起点仍是**请求那一刻**,渐显不重来。
			pendingBlackoutMs = Math.max(1L, durationMs);
			pendingBlackoutAt = System.currentTimeMillis();
		}
	}

	/**
	 * 去黑:黑幕渐显到完全透明(越过动画高度时调用,与镜头动画同瞬间启动)。
	 * 起点按**此刻真实黑度**回填——去黑是从 1.0 降到 0 的斜坡,直接把起点设成 now
	 * 会让 alpha 一帧变 1.0;若此时黑幕只是半透明(例如对准期取消压黑的那次调用),
	 * 就会闪一下**全黑**再淡出。实测该路径跳变可达 +170 级。
	 */
	public static void requestUnopaque() {
		requestUnopaqueTo(0f);
	}

	/**
	 * 退回「半透明压暗」档(而不是全透明):**传送压黑结束**后用。
	 *
	 * <p>传送落地之后那段(装备检查 / 走到起飞点 / 对准)没有运镜镜头、也没有定格照片接管,
	 * 一路降到全透明等于把世界直接还给玩家(用户口径 2026-09-26「不能让玩家看见怎么飞的」)。
	 * 所以这里降到平时的 PEAK_ALPHA 就停,黑幕继续盖着,进度条照常显示。
	 */
	public static void requestDim() {
		requestUnopaqueTo(PEAK_ALPHA * dimFactor());
	}

	/** 去黑到指定目标黑度(floor):从当前黑度连续降到 floor,切换点按已走比例回填,不跳变。 */
	private static void requestUnopaqueTo(float floor) {
		TakeoffMask mask = phaseTarget();
		if (mask != null) {
			long now = System.currentTimeMillis();
			float cur = mask.currentAlpha(now) * mask.peakMul(); // 切换前的真实黑度
			mask.opaque = false;
			mask.loadingOnly = false;
			mask.redarkenAt = -1;
			mask.unopaqueFloor = Math.max(0f, Math.min(1f, floor));
			float span = Math.max(0.0001f, 1f - mask.unopaqueFloor);
			mask.unopaqueAt = now - (long) ((1f - Math.min(1f, cur)) / span * UNOPAQUE_MS);
		} else {
			pendingBlackoutMs = 0; // 遮罩还没上场:顺手撤掉还没生效的压黑请求
		}
	}

	/**
	 * 重新压暗:定格照片上屏后黑幕从透明渐显到 PEAK_ALPHA,压暗其下的模糊地图。
	 * 拒绝在压黑中调用——那一刻黑度是 1.0,而重新压暗是从 0 起算的,会让画面一帧内
	 * 从全黑跳到全亮。起点按当前真实黑度回填,保证与去黑/淡入的衔接连续。
	 */
	public static void requestRedarken() {
		TakeoffMask mask = phaseTarget();
		if (mask != null && !mask.opaque && mask.redarkenAt < 0) {
			long now = System.currentTimeMillis();
			float peak = PEAK_ALPHA * dimFactor();
			float cur = mask.currentAlpha(now) * (mask.unopaqueAt > 0 ? 1f : peak);
			float target = Math.max(0f, Math.min(1f, cur / peak));
			mask.unopaqueAt = -1;
			mask.redarkenAt = now - (long) (target * REDARKEN_MS);
		}
	}

	/** 黑幕是否已压到全不透明(起飞流程据此等黑再点火)。 */
	public static boolean isOpaque() {
		Minecraft mc = Minecraft.getInstance();
		return mc.gui.screen() instanceof TakeoffMask mask
				&& mask.renderedBlackAlpha == 255
				&& mask.currentAlpha(System.currentTimeMillis()) * mask.peakMul() >= 0.999f;
	}

	/** 请求关闭:先播淡出动画,动画结束才真正 setScreen(null)。重复调用无害。 */
	public static void requestHide() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui.screen() instanceof TakeoffMask mask && !mask.closing) {
			mask.closing = true;
			mask.revealing = false;
			mask.fadeOutAt = System.currentTimeMillis();
			mask.fadeOutFrom = mask.currentAlpha(mask.fadeOutAt);
			// 淡出时长按**当前实际黑度**缩放(2026-09-26 数据口径):这段遮罩还占着屏幕、
			// tickCineOut 也还没收尾,是每趟都命中的固定尾巴 —— 实测 10/10 笔都中,值 0.3s/趟。
			// 从半透明压暗档(0.62)起步只要 ~370ms;从全黑起步仍然要满 600ms(那样才不显得硬切)。
			// requestReveal 那条路有自己的时长,不走这里。
			mask.fadeOutDur = Math.max(200L,
					(long) (FADE_MS * Math.max(0.15f, Math.min(1f, mask.fadeOutFrom))));
		}
	}

	/** 立即关闭(终止飞行流程/强制退出的兜底,不播动画——画面马上还给玩家)。 */
	public static void hide() {
		// 运镜接管中玩家手动关遮罩:经 ENTER 柔和滑回,避免高空俯视一帧切回
		FlightCameraDirector.softRelease();
		clearFreeze();
		clearHudOverrides();
		WallpaperService.discardPrepared();   // 没用上的预解码壁纸别占着内存
		live = null;            // 本趟的遮罩实例作废,restoreScreen 不再拿它回补
		pendingBlackoutMs = 0;  // 还没生效的压黑请求一并撤掉
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui.screen() instanceof TakeoffMask) mc.gui.setScreen(null);
	}

	/**
	 * 清掉写在 FastArrivalHud 上的静态覆盖值。
	 * 这两个字段是**静态**的,会跨遮罩实例存活;不清的话手动关罩(空格+E)或跨航班之后,
	 * 世界 HUD 会顶着上一班遗留的 loading 扫光/淡出系数继续画。
	 */
	private static void clearHudOverrides() {
		FastArrivalHud.maskTextFade = 1f;
		FastArrivalHud.maskLoadingOnly = false;
	}

	public static boolean isVisible() {
		// MaskedPause(遮罩之上的暂停菜单)也算「遮罩在场」:它自己会铺遮罩那一层,
		// 而且这期间绝不能让 LocalFlightManager 的兜底把遮罩设回去顶掉菜单。
		Minecraft mc = Minecraft.getInstance();
		return mc.gui.screen() instanceof TakeoffMask || mc.gui.screen() instanceof MaskedPause;
	}

	/**
	 * 遮罩之上的暂停菜单(用户口径 2026-09-26:「我按下 esc 为什么退出遮罩了,退出 esc 界面后
	 * 又恢复了,割裂感太强」)。
	 *
	 * <p>原版一个时刻只能有一个 Screen,所以「开菜单」以前必然把遮罩顶掉 —— 于是按下 ESC
	 * 看到世界、关掉菜单遮罩又盖回来,来回一刀切。这里改成:ESC 打开的是**这一张**菜单,
	 * 它先把遮罩整层画一遍、再把原版暂停菜单画在上面。遮罩从头到尾都在屏幕上,
	 * 关掉菜单(mc.gui.setScreen(null))后由 LocalFlightManager 的兜底把**同一个实例**接回去,
	 * 相位没变、画面逐像素一致,所以看不到任何切换。
	 *
	 * <p>只接管暂停菜单这一层。从菜单里再点进「设置/统计」等子界面时,原版会 setScreen 到
	 * 那个子界面,遮罩仍会被顶掉(子界面 Done 回来时又回到这张菜单,遮罩随之回来)。
	 */
	public static final class MaskedPause extends PauseScreen {
		MaskedPause() {
			super(true);
		}

		/** 不给菜单画原版的模糊/压暗底色:底下就是遮罩,再糊一次只会把黑幕抹灰。 */
		@Override
		protected void extractBlurredBackground(GuiGraphicsExtractor graphics) {
		}

		@Override
		public void extractMenuBackground(GuiGraphicsExtractor graphics) {
		}

		/**
		 * 关菜单时**直接把遮罩接回来**,不走 {@code setScreen(null)}。
		 *
		 * <p>用户口径 2026-09-26:「我再按下 esc 或者手动退出这个界面回到游戏,会闪现一下游戏内画面
		 * 然后再是我们的界面」。原版路径是 setScreen(null) → 那一刻 mc.gui.screen() 为空 → **这一帧画的就是
		 * 世界**,要等 LocalFlightManager 下一 tick 的兜底才把遮罩接回来 —— 中间那一帧世界就是「闪现」。
		 * 这里跳过中间态:点「回到游戏」/按 ESC 时同一帧就把遮罩设回去,一帧都不露。
		 */
		@Override
		public void onClose() {
			Minecraft mc = Minecraft.getInstance();
			if (live != null && !manuallyDismissed && isEnabled()) {
				mc.gui.setScreen(live);
				return;
			}
			super.onClose();
		}

		@Override
		public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			TakeoffMask mask = live;
			if (mask != null) mask.renderMask(graphics, mouseX, mouseY, partialTick);
			super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		}
	}

	/** 捕捉窗口中(照片未就绪):HUD 应跳过渲染,防烤进照片。与 render 用同一判据与同一上限。 */
	public static boolean isCapturing() {
		return captureBlank();
	}

	/** 捕捉窗判据(render 与 HUD 必须同口径,否则会出现"遮罩已恢复绘制、HUD 还在躲"的错位)。 */
	private static boolean captureBlank() {
		return freezeArmed && freezeTextures == null
				&& System.currentTimeMillis() - freezeArmedAtMs < CAPTURE_BLANK_MS;
	}

	/** 定格照片是否已完全铺满(交叉淡化跑完):此时世界渲染才会被完全遮住。 */
	public static boolean isFreezeFullyShown() {
		return freezeTextures != null && freezeShowAtMs > 0
				&& System.currentTimeMillis() - freezeShowAtMs >= FREEZE_FADE_MS;
	}

	/**
	 * 当前黑幕进度 0..1(淡入/压黑/去黑/重新压暗/淡出统一口径)。
	 * 相位优先级:压黑 > 重新压暗 > 去黑 > 淡入。三者互斥(切换时互相清起点)。
	 */
	private float currentAlpha(long now) {
		if (opaque) return Math.min(1f, (now - opaqueAt) / (float) opaqueMs);
		if (redarkenAt > 0) return Math.min(1f, (now - redarkenAt) / (float) REDARKEN_MS);
		if (unopaqueAt > 0) {
			// 从 1.0 连续降到 unopaqueFloor(0=全透明 / PEAK_ALPHA=退回半透明压暗)
			float t = Math.min(1f, (now - unopaqueAt) / (float) UNOPAQUE_MS);
			return unopaqueFloor + (1f - unopaqueFloor) * (1f - t);
		}
		if (fadeInAt == 0) return 0f;
		return Math.min(1f, (now - fadeInAt) / (float) FADE_MS);
	}

	/**
	 * 起飞黑屏期的 loading 系数(用户 2026-09-13:全黑下要有 loading,GT 抬起镜头一开始就渐隐)。
	 * 黑幕压到全黑后渐显;`FlightCameraDirector` 一接管(EXIT_BODY 开始,与去黑同瞬间)就渐隐。
	 */
	private float takeoffBlackoutFade(long now, int a) {
		if (FlightCameraDirector.active()) {
			if (cineStartAt < 0) cineStartAt = now;
			return Math.max(0f, 1f - (now - cineStartAt) / 600f);
		}
		cineStartAt = -1;
		if (a < 250) {
			blackoutLoadingAt = -1; // 还没黑透:不显示,并重置渐显起点
			return 0f;
		}
		if (blackoutLoadingAt < 0) blackoutLoadingAt = now;
		return Math.min(1f, (now - blackoutLoadingAt) / 600f);
	}

	/** 本帧是否画壁纸:壁纸只服务于"纯遮罩"路径;运镜流程从黑屏直接进照片,不画壁纸。 */
	private static boolean wallpaperPath() {
		cn.oleda.find.FindConfig cfg = OledaFind.config();
		return cfg == null || !cfg.localTransitionCamera || LocalFlightManager.waypointFullscreenForced();
	}

	/** 惰性取壁纸(首次真正要画时才解码;运镜流程永远走不到这里,省掉 8MB PNG 解码)。 */
	private WallpaperService.Wallpaper wallOrNull() {
		if (!wallResolved) {
			wallResolved = true;
			cn.oleda.find.FindConfig cfg = OledaFind.config();
			wall = WallpaperService.pickRandom(cfg != null && cfg.localWallpaperOnly);
			// 诊断:壁纸选择结果(null=无可用壁纸只画黑幕),排查重启/解压/目录问题看日志即可
			System.out.println("[Oleda] 起飞遮罩壁纸: "
					+ (wall == null ? "无(仅本地=" + (cfg != null && cfg.localWallpaperOnly) + "),只画黑幕"
							: wall.source() + " " + wall.width() + "x" + wall.height()));
		}
		return wall;
	}

	/** 运镜渲染路径(静态冻结帧+高斯模糊+压暗,无壁纸):导演接管中或刚压过黑(淡出中)走这里。 */
	private boolean cinePath() {
		cn.oleda.find.FindConfig cfg = OledaFind.config();
		return cfg != null && cfg.localTransitionCamera && !LocalFlightManager.waypointFullscreenForced()
				&& (FlightCameraDirector.active() || wasOpaque);
	}

	/** 压暗档系数(设置→个性化→遮罩压暗滑块):0浅=0.7,1中=1.0,2深=1.3;只缩放半透明峰值。 */
	private static float dimFactor() {
		cn.oleda.find.FindConfig cfg = OledaFind.config();
		int level = cfg == null ? 1 : cfg.localMaskDimLevel;
		if (level <= 0) return 0.7f;
		if (level >= 2) return 1.3f;
		return 1.0f;
	}

	/** 回归揭示中(黑幕从真 1.0 往下淡,峰值锁定 1 不随压暗档);淡出时长 ms(揭示 3200,普通 600)。 */
	private boolean revealing;
	private long fadeOutDur = FADE_MS;
	/** 锁定段起点(ms):霜化层与文字慢显的基准;到达后组件渐隐只留 loading。 */
	private long lockStartMs = -1;
	private boolean loadingOnly;
	/** 黑透时刻(ms,-1=还没黑透过):进度条严格跟在黑屏后面,以这一刻起算渐显。 */
	private long blackoutDoneAt = -1;
	/** 去黑相位的目标黑度(0=全透明,见 requestUnopaque;PEAK_ALPHA=退回半透明压暗,见 requestDim)。 */
	private float unopaqueFloor = 0f;

	/** 定格帧(〇.9.31):拉起终点拷屏,巡航全程当静态底图(像素不依赖区块,虚空无从谈起)。 */
	private static final int FREEZE_MAX_LEVELS = 12;
	private static final Identifier[] FREEZE_IDS;
	static {
		Identifier[] ids = new Identifier[FREEZE_MAX_LEVELS];
		for (int i = 0; i < FREEZE_MAX_LEVELS; i++) {
			ids[i] = Identifier.fromNamespaceAndPath("oleda", "freeze_frame_" + i);
		}
		FREEZE_IDS = ids;
	}
	/** 后台模糊好的**多档**小图(工作线程生产,渲染线程消费装配)。 */
	private static volatile com.mojang.blaze3d.platform.NativeImage[] readyLevels;
	/** 发布/消费/清理三方的互斥锁;以及"本次捕捉"的世代号(作废在途结果用)。 */
	private static final Object FREEZE_LOCK = new Object();
	private static int freezeGeneration;

	/** 关掉一组工作图(容 null/容重复调用)。 */
	private static void closeLevels(com.mojang.blaze3d.platform.NativeImage[] imgs) {
		if (imgs == null) return;
		for (com.mojang.blaze3d.platform.NativeImage im : imgs) {
			try {
				if (im != null) im.close();
			} catch (RuntimeException ignored) {
			}
		}
	}
	private static final java.util.concurrent.ExecutorService FREEZE_WORKER =
			java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
				Thread t = new Thread(r, "oleda-freeze-blur");
				t.setDaemon(true);
				return t;
			});
	private static DynamicTexture[] freezeTextures;
	private static int freezeW = -1;
	private static int freezeH = -1;
	private static boolean freezeArmed;
	private static boolean freezeReadbackSent;
	/**
	 * 读屏已在途、结果未回来的真闩锁。缺了它,每 tick 轮询都会重发一次全屏回读
	 * (pollFreezeReady 的 freezeReadbackSent 只挡一拍),worker 队列里就会堆 2~3 张图,
	 * 每张落地都重装一次纹理+打一行"定格装配"——这就是一班装配 3 次/2 次的根因。
	 */
	private static volatile boolean freezeInFlight;
	/** 本次捕捉已派发次数(失败可重试,但有上限,防止每 tick 重发的老毛病换皮复活)。 */
	private static volatile int freezeAttempts;
	/** 单次捕捉最多派发几次读屏。 */
	private static final int FREEZE_MAX_ATTEMPTS = 3;
	/** 布防时刻(ms):用于给"捕捉窗内不画"设上限,防读屏卡死时整个巡航段都空白。 */
	private static long freezeArmedAtMs;
	/**
	 * 捕捉窗最长"不画"时长(ms)。读屏在布防后第 2 拍发出,窗口只需覆盖那几帧;
	 * 留 600ms 富余。超时后即使照片没来也恢复绘制——否则读屏卡死会让遮罩空白到 10s 看门狗。
	 */
	private static final long CAPTURE_BLANK_MS = 600;
	/** 捕捉窗前 hideGui 原值(装配成功/废弃时还回,随后置 null 防重复还原)。 */
	private static Boolean capturePrevHideGui;
	/** 照片上屏时刻(ms):上屏后按 FREEZE_FADE_MS 与直播做交叉淡化,无缝切换。 */
	private static long freezeShowAtMs = -1;
	private static final long FREEZE_FADE_MS = 400;
	/** CPU 预模糊:工作分辨率最长边 + 两遍 box 模糊半径(一次性成本,每帧零消耗)。
	 *  让"模糊"看起来像模糊的是**降采样**(压掉高频再放大);工作分辨率必须显著低于
	 *  屏幕分辨率,否则 1:1 下只剩一点点 box 平滑,肉眼等于没糊。 */
	private static final int FREEZE_BLUR_TARGET = 640;
	private static final int FREEZE_BLUR_RADIUS = 3;
	/**
	 * 各档工作分辨率下的模糊半径 = **连续整数 1,2,3,...**(不缩放、不跳号)。
	 * 半径连续,相邻档的 σ 差就恒定很小,交叉淡化时看不出台阶。
	 * "定格模糊强度"设置改的是**用几档**(从而决定末端最重半径),而不是缩放半径——
	 * 缩放会把 1→2 拉成 1→3,那一下是 74% 的 σ 跳变,肉眼可见。
	 */
	private static int[] freezeLevelRadii(int levels) {
		int nLevels = Math.max(1, Math.min(FREEZE_MAX_LEVELS, levels));
		int[] r = new int[nLevels];
		for (int i = 0; i < nLevels; i++) r[i] = i + 1;
		return r;
	}
	/** 模糊从最轻档爬到最重档的时长(ms)。档位多了,时长同步拉长才均匀。 */
	private static final long FREEZE_BLUR_RAMP_MS = 2400;

	/** 按设置→高级→定格模糊强度(测试滑块 A:0 轻/1 中/2 重)取本次预模糊参数。 */
	private static int[] freezeBlurParams() {
		int level = 1;
		try {
			cn.oleda.find.FindConfig cfg = OledaFind.config();
			if (cfg != null) level = cfg.localTestSliderA;
		} catch (RuntimeException ignored) {
		}
		// 数值是"用几档"(半径 = 1..n 连续整数)。工作分辨率 480 下 4x4 降采样只贡献
		// 约 4.5px 的 σ,所以这里每一档看起来都是**霜化**而不是糊成一坨颜色。
		// 旧版工作分辨率 320(6x 降采样,自带 ~10px)+ 9~12 档,末端到 58~76px,太重了。
		// 工作分辨率 640(1920 窗口下 div=3):降采样自身的模糊贡献降到约 2.4px,
		// 档位才真正只由盒滤波决定。旧版 480 是 div=4,光降采样就 4.5px,叠加后发灰。
		if (level <= 0) return new int[]{640, 2};   // 轻:σ≈8px(只是柔化)
		if (level >= 2) return new int[]{640, 6};   // 重:σ≈20px
		return new int[]{FREEZE_BLUR_TARGET, 3};    // 中:σ≈10px(默认,磨砂玻璃)
	}

	/**
	 * 开始定格捕捉(管理器在拉起完成后调一次):先藏遮罩腾出纯世界帧,随后读屏。
	 * 读屏是异步 GPU 回读,纹理要在渲染线程装配(见 render 首部消费)。
	 * 捕捉窗内同时藏起原版 HUD(hideGui),保证照片是纯游戏世界渲染、不带任何 UI；
	 * 纹理装好(或捕捉废弃)时按原值还回。
	 */
	public static void beginFreezeCapture() {
		Minecraft mc = Minecraft.getInstance();
		// 遮罩不在屏幕上(玩家 ESC / 空格+E 手动关掉了)就不布防:此时 hideGui 与
		// capturePrevHideGui 没有配对归还者,一旦布防会留下"全程没有 HUD"且不可恢复。
		if (mc == null || !(mc.gui.screen() instanceof TakeoffMask)) return;
		clearFreeze();
		// 运镜接管期间 HUD 归 CineHud 所有(它自己 save/restore,且在 EXIT_BODY 就藏了);
		// 本类再插一手会和它打架——所以只在**没有导演接管**时才由本类临时藏 HUD。
		if (mc.options != null && !FlightCameraDirector.active()) {
			capturePrevHideGui = true;
			HudHide.hold(mc, TakeoffMask.class, true);
		}
		freezeArmed = true;
		freezeReadbackSent = false;
		freezeInFlight = false;
		freezeAttempts = 0;
		freezeArmedAtMs = System.currentTimeMillis();
	}

	/** 定格是否就绪(管理器每 tick 轮询):第二拍发起读屏,纹理装好即 true。失败/超时由调用方兜底。 */
	public static boolean pollFreezeReady() {
		if (freezeTextures != null) return true;
		if (!freezeArmed) return false;
		if (readyLevels != null) return true; // 本帧就会装配
		if (freezeInFlight) return false;    // 已派发、结果未回:等,绝不重复发起
		if (freezeAttempts >= FREEZE_MAX_ATTEMPTS) return false; // 连续失败:放弃,交给看门狗降级
		if (!freezeReadbackSent) {
			// 再等一拍的标记位由调用方 tick 推进(第一次 poll 只摆拍,第二次才读屏)
			freezeReadbackSent = true;
			return false;
		}
		freezeInFlight = true;
		freezeAttempts++;
		final int gen = freezeGeneration;
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null) {
				freezeInFlight = false;
				return false;
			}
			var main = mc.gameRenderer.mainRenderTarget();
			if (main == null) {
				freezeInFlight = false;
				return false;
			}
			// 读屏回调在后台线程做降采样+模糊,渲染线程只做纹理装配,满帧不受影响
			Screenshot.takeScreenshot(main, img -> FREEZE_WORKER.execute(() -> {
				com.mojang.blaze3d.platform.NativeImage[] levels = null;
				try {
					levels = blurredLevels(img, freezeBlurParams());
				} catch (RuntimeException | Error e) {
					// 连 Error 一起接:NativeImage 的分配路径会抛 OutOfMemoryError,漏掉它
					// 闩锁就永远不释放,整趟飞行再也拍不到照片且没有任何日志。
					System.out.println("[Oleda] 定格预模糊失败(第 " + freezeAttempts + "/"
							+ FREEZE_MAX_ATTEMPTS + " 次): " + e);
				} finally {
					try {
						img.close();
					} catch (RuntimeException ignored) {
					}
				}
				if (levels != null) {
					com.mojang.blaze3d.platform.NativeImage[] superseded = null;
					boolean stale;
					synchronized (FREEZE_LOCK) {
						stale = gen != freezeGeneration;
						if (!stale) {
							superseded = readyLevels;
							readyLevels = levels;
						}
					}
					if (stale) {
						// 这一捕已被 clearFreeze 作废(玩家中途关罩):自己关掉。
						// 不能留在 readyLevels 里等"下次有人消费"——遮罩已经不渲染了,没人会来,
						// 那是堆外内存,泄漏到 JVM 退出。
						closeLevels(levels);
					} else {
						closeLevels(superseded);
					}
				} else {
					freezeInFlight = false; // 失败释放闩锁,允许下一拍重试(受 FREEZE_MAX_ATTEMPTS 限制)
				}
			}));
		} catch (RuntimeException e) {
			System.out.println("[Oleda] 定格读屏失败,巡航改直播: " + e.getMessage());
			clearFreeze();
		}
		return false;
	}

	/** 是否有定格可用。 */
	public static boolean hasFreeze() {
		return freezeTextures != null;
	}

	/** 清定格(新开捕捉/流程复位时调,防 GPU 泄漏；同时还回捕捉窗藏起的 HUD)。 */
	public static void clearFreeze() {
		freezeArmed = false;
		freezeReadbackSent = false;
		freezeInFlight = false;
		freezeShowAtMs = -1;
		freezeGeneration++; // 作废所有在途的 worker 结果(它们会在发布时自己关掉)
		com.mojang.blaze3d.platform.NativeImage[] ready;
		synchronized (FREEZE_LOCK) {
			ready = readyLevels;
			readyLevels = null;
		}
		closeLevels(ready);
		restoreCaptureHud();
		if (freezeTextures != null) {
			Minecraft mc = null;
			try {
				mc = Minecraft.getInstance();
			} catch (RuntimeException ignored) {
			}
			for (int i = 0; i < freezeTextures.length; i++) {
				if (freezeTextures[i] == null) continue;
				try {
					if (mc != null && mc.getTextureManager() != null) {
						mc.getTextureManager().release(FREEZE_IDS[i]);
					}
				} catch (RuntimeException ignored) {
				}
				try {
					freezeTextures[i].close(); // 幂等;release 已关过也只是空操作
				} catch (RuntimeException ignored) {
				}
				freezeTextures[i] = null;
			}
			freezeTextures = null;
		}
		freezeW = -1;
		freezeH = -1;
	}

	/** 回归揭示:黑幕从当前(≈1.0)按 durationMs 淡出,露出其下的回归动画(与 PUSH 同步调)。 */
	public static void requestReveal(long durationMs) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui.screen() instanceof TakeoffMask mask && !mask.closing) {
			mask.closing = true;
			mask.revealing = true;
			mask.fadeOutAt = System.currentTimeMillis();
			mask.fadeOutFrom = mask.currentAlpha(mask.fadeOutAt);
			mask.fadeOutDur = Math.max(200L, durationMs);
		}
	}

	/**
	 * 切换流程永不当菜单层:直接吞掉原版模糊钩子,MC 背景模糊选项对本流程永远无效。
	 * （反编译实证：模糊只发生在 Screen 调 renderBackground→renderBlurredBackground 时；
	 * 本类 render 从不调 super/背景方法，这里再加一道双保险。）
	 */
	@Override
	protected void extractBlurredBackground(GuiGraphicsExtractor graphics) {
	}

	/** 还回捕捉窗藏起的 HUD(成功/废弃/复位统一走这里,一次性)。 */
	private static void restoreCaptureHud() {
		if (capturePrevHideGui == null) return;
		try {
			Minecraft mc = Minecraft.getInstance();
			HudHide.release(mc, TakeoffMask.class);
		} catch (RuntimeException ignored) {
		}
		capturePrevHideGui = null;
	}

	/** 定格装配(渲染线程只做纹理装配,降采样+模糊已在后台线程做完,满帧不受影响)。 */
	private static void installFreezeTexture() {
		com.mojang.blaze3d.platform.NativeImage[] levels;
		synchronized (FREEZE_LOCK) {
			levels = readyLevels;
			readyLevels = null;
		}
		if (levels == null) return;
		if (!freezeArmed && freezeTextures == null) {
			for (com.mojang.blaze3d.platform.NativeImage li : levels) {
				try {
					if (li != null) li.close();
				} catch (RuntimeException ignored) {
				}
			}
			return;
		}
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null || mc.getTextureManager() == null) {
				for (com.mojang.blaze3d.platform.NativeImage li : levels) {
					try {
						if (li != null) li.close();
					} catch (RuntimeException ignored) {
					}
				}
				return;
			}
			freezeTextures = new DynamicTexture[levels.length];
			int w = 0, h = 0;
			for (int i = 0; i < levels.length; i++) {
				if (levels[i] == null) continue;
				w = levels[i].getWidth();
				h = levels[i].getHeight();
				final int idx = i;
				com.mojang.blaze3d.platform.NativeImage owned = levels[i];
				levels[i] = null;
				try {
					freezeTextures[i] = new DynamicTexture(() -> "oleda-freeze" + idx, owned);
				} catch (RuntimeException | Error e) {
					// 构造失败 = owned 从未被接走,必须自己关(否则堆外内存永久泄漏)
					try { owned.close(); } catch (RuntimeException ignored) { }
					throw e;
				}
				// 双线性放大。DynamicTexture 构造时把 sampler 定死为 getRepeat(NEAREST),
				// 而 1.21.11 没有 public setter —— 不换的话 320 宽的小图会被最近邻拉到 1920,
				// 出来是一格一格的方块,这正是"模糊不细腻"的主因(算法再对也救不回来)。
				try {
					((cn.oleda.find.mixin.J) (Object) freezeTextures[i])
							.oleda$setSampler(com.mojang.blaze3d.systems.RenderSystem.getSamplerCache()
									.getClampToEdge(com.mojang.renderpearl.api.textures.FilterMode.LINEAR));
				} catch (RuntimeException ignored) {
					// 取样器设置失败不致命:退化成原来的最近邻,只是不够细腻
				}
				mc.getTextureManager().register(FREEZE_IDS[i], freezeTextures[i]);
			}
			freezeW = w;
			freezeH = h;
			// 只在首次装配时锚定交叉淡化起点:同一次捕捉的替换不该重播淡入
			if (freezeShowAtMs < 0) freezeShowAtMs = System.currentTimeMillis();
			double py = -1;
			try {
				if (mc.player != null) py = mc.player.getY();
			} catch (RuntimeException ignored) {
			}
			// 记**完整机位姿态**而不是只记 Y:用户要确认"照片就是上升动画最终机位拍的",
			// 那就得能和巡航段的 [Oleda][cam] 行逐字节比对(位置/朝向都要有)。
			String pose = "-";
			try {
				FlightCameraDirector.Frame fr = FlightCameraDirector.lockedCameraPose();
				if (fr != null) {
					pose = String.format(java.util.Locale.ROOT, "(%.3f,%.3f,%.3f) yaw=%.3f pitch=%.3f",
							fr.pos().x(), fr.pos().y, fr.pos().z(), fr.yaw(), fr.pitch());
				}
			} catch (RuntimeException ignored) {
			}
			System.out.println("[Oleda] 定格装配(预模糊): " + freezeW + "x" + freezeH
					+ " 玩家Y=" + (int) py + " 相位=" + FlightCameraDirector.phase()
					+ " 拍摄机位=" + pose);
		} catch (RuntimeException | Error e) {
			// 连 Error 一起接(NativeImage 分配会抛 OOM):否则半装的数组 + 未接管的图
			// 全部变成不可达的堆外内存——NativeImage 没有 Cleaner,泄漏到 JVM 退出为止。
			System.out.println("[Oleda] 定格装配失败,巡航改直播: " + e);
			for (com.mojang.blaze3d.platform.NativeImage li : levels) {
				try {
					if (li != null) li.close();
				} catch (RuntimeException ignored) {
				}
			}
			clearFreeze();
			return;
		}
		restoreCaptureHud();
	}

	/**
	 * CPU 预模糊:**一次产出多档半径**的工作图,渲染时按时间在相邻档之间交叉淡化——
	 * 于是观感是"模糊半径由小变大"的渐糊,而不是"预先糊好一张再用透明度淡入"。
	 * 用户明确要前者。
	 *
	 * 成本:降采样后只有几十万像素,每档 6 遍盒滤波,4 档合计仍是毫秒级,且全程在后台线程。
	 */
	private static com.mojang.blaze3d.platform.NativeImage[] blurredLevels(
			com.mojang.blaze3d.platform.NativeImage src, int[] params) {
		int targetLong = params != null && params.length > 0 && params[0] > 0 ? params[0] : FREEZE_BLUR_TARGET;
		int maxRadius = params != null && params.length > 1 && params[1] >= 0 ? params[1] : FREEZE_BLUR_RADIUS;
		final int[] radii = freezeLevelRadii(maxRadius);
		int w = src.getWidth(), h = src.getHeight();
		// 向上取整:整数除法会让 1920/1600 = 1,目标分辨率落空、等于没降采样(默认档因此
		// 一直"没有模糊")。ceil 保证实际工作分辨率不高于目标。
		int div = Math.max(1, (int) Math.ceil(Math.max(w, h) / (double) Math.max(1, targetLong)));
		int sw = Math.max(1, w / div), sh = Math.max(1, h / div);
		com.mojang.blaze3d.platform.NativeImage a =
				new com.mojang.blaze3d.platform.NativeImage(sw, sh, false);
		for (int y = 0; y < sh; y++) {
			for (int x = 0; x < sw; x++) {
				long r = 0, g = 0, b = 0, al = 0;
				int n = 0;
				for (int sy = y * div; sy < Math.min(h, (y + 1) * div); sy++) {
					for (int sx = x * div; sx < Math.min(w, (x + 1) * div); sx++) {
						int v = src.getPixel(sx, sy);
						r += v & 0xFF;
						g += (v >> 8) & 0xFF;
						b += (v >> 16) & 0xFF;
						al += (v >>> 24) & 0xFF;
						n++;
					}
				}
				if (n <= 0) n = 1;
				// **强制不透明**(alpha 恒 0xFF):主渲染目标的色纹理 alpha 不保证是 255,
				// 一旦小于 255,照片就是半透明的——会和底下的直播世界叠在一起,观感就是
				// "模糊之后发灰/发虚"。照片的职责是盖住世界,不是和它混合。
				a.setPixel(x, y, 0xFF000000 | (int) (b / n) << 16 | (int) (g / n) << 8 | (int) (r / n));
			}
		}
		com.mojang.blaze3d.platform.NativeImage[] out =
				new com.mojang.blaze3d.platform.NativeImage[radii.length];
		try {
			for (int lv = 0; lv < radii.length; lv++) {
				out[lv] = boxBlurredCopyOf(a, radii[lv]);
			}
		} catch (RuntimeException | Error e) {
			// 半途失败也要把已建好的层和底图关掉,否则它们再也无人引用(堆外内存,不回收)
			for (com.mojang.blaze3d.platform.NativeImage oi : out) {
				try {
					if (oi != null) oi.close();
				} catch (RuntimeException ignored) {
				}
			}
			try {
				a.close();
			} catch (RuntimeException ignored) {
			}
			throw e;
		}
		a.close();
		return out;
	}

	/** 复制一份再跑三遍盒式模糊 ≈ 高斯(中心极限定理):单遍盒滤波频响是 sinc 形、有方波感,
	 *  三遍后已很接近高斯核。输入不被修改,多档共用同一张底图。 */
	private static com.mojang.blaze3d.platform.NativeImage boxBlurredCopyOf(
			com.mojang.blaze3d.platform.NativeImage base, int radius) {
		int w = base.getWidth(), h = base.getHeight();
		com.mojang.blaze3d.platform.NativeImage a =
				new com.mojang.blaze3d.platform.NativeImage(w, h, false);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				a.setPixel(x, y, base.getPixel(x, y));
			}
		}
		com.mojang.blaze3d.platform.NativeImage b =
				new com.mojang.blaze3d.platform.NativeImage(w, h, false);
		try {
			boxBlurPass(a, b, radius, true);
			boxBlurPass(b, a, radius, false);
			boxBlurPass(a, b, radius, true);
			boxBlurPass(b, a, radius, false);
			boxBlurPass(a, b, radius, true);
			boxBlurPass(b, a, radius, false);
		} catch (RuntimeException | Error e) {
			try {
				b.close();
			} catch (RuntimeException ignored) {
			}
			try {
				a.close();
			} catch (RuntimeException ignored) {
			}
			throw e;
		}
		b.close();
		return a;
	}

	/**
	 * 一遍 box 模糊(horizontal=true 按行,否则按列),边缘钳制。
	 *
	 * 用**滑动窗口 + running sum**:每个像素只做「加进一个、减去一个」,与半径无关是 O(1)。
	 * 朴素的每像素重扫 (2r+1) 个采样在半径 12 时是 25 次/像素,10 档 6 遍共 41M 次堆外
	 * 读写,在后台线程上会逼近捕捉窗上限;滑动窗口把它压到约 6.5M,快了约 6 倍。
	 */
	private static void boxBlurPass(com.mojang.blaze3d.platform.NativeImage src,
			com.mojang.blaze3d.platform.NativeImage dst, int radius, boolean horizontal) {
		int w = src.getWidth(), h = src.getHeight();
		int r = Math.max(0, radius);
		int len = r * 2 + 1;
		int outer = horizontal ? h : w;
		int inner = horizontal ? w : h;
		for (int o = 0; o < outer; o++) {
			long rr = 0, gg = 0, bb = 0, aa = 0;
			// 初始窗口 [0-r, 0+r](越界钳到边缘)
			for (int k = -r; k <= r; k++) {
				int v = sample(src, horizontal, o, clampIdx(k, inner));
				rr += v & 0xFF;
				gg += (v >> 8) & 0xFF;
				bb += (v >> 16) & 0xFF;
				aa += (v >>> 24) & 0xFF;
			}
			for (int i = 0; i < inner; i++) {
				int packed = (int) (aa / len) << 24 | (int) (bb / len) << 16
						| (int) (gg / len) << 8 | (int) (rr / len);
				if (horizontal) {
					dst.setPixel(i, o, packed);
				} else {
					dst.setPixel(o, i, packed);
				}
				// 窗口右移:加入 i+r+1,移除 i-r
				int add = sample(src, horizontal, o, clampIdx(i + r + 1, inner));
				int rem = sample(src, horizontal, o, clampIdx(i - r, inner));
				rr += (add & 0xFF) - (rem & 0xFF);
				gg += ((add >> 8) & 0xFF) - ((rem >> 8) & 0xFF);
				bb += ((add >> 16) & 0xFF) - ((rem >> 16) & 0xFF);
				aa += ((add >>> 24) & 0xFF) - ((rem >>> 24) & 0xFF);
			}
		}
	}

	private static int clampIdx(int v, int n) {
		return v < 0 ? 0 : (v >= n ? n - 1 : v);
	}

	private static int sample(com.mojang.blaze3d.platform.NativeImage img, boolean horizontal, int o, int i) {
		return horizontal ? img.getPixel(i, o) : img.getPixel(o, i);
	}

	/** 诊断:当前黑度 0..1(每秒诊断日志用)。 */
	public static float debugAlpha() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui.screen() instanceof TakeoffMask mask) {
			return mask.currentAlpha(System.currentTimeMillis()) * mask.peakMul();
		}
		return -1f;
	}

	/** 定格绘制:照片全屏 cover 铺底(居中裁采样区再缩放到全屏,窗口比例变化不拉伸)。 */
	private void drawFreeze(GuiGraphicsExtractor graphics, int sw, int sh) {
		drawFreezeAlpha(graphics, sw, sh, 255, 0);
	}

	/** 定格绘制(指定模糊档位 + 透明度)。 */
	private void drawFreezeAlpha(GuiGraphicsExtractor graphics, int sw, int sh, int alpha, int level) {
		if (freezeTextures == null || freezeW <= 0 || freezeH <= 0) return;
		int lv = level < 0 ? 0 : Math.min(level, freezeTextures.length - 1);
		if (freezeTextures[lv] == null) return;
		int a = Math.max(0, Math.min(255, alpha));
		if (a <= 0) return;
		int tint = (a << 24) | 0xFFFFFF;
		float targetAspect = sw / (float) Math.max(1, sh);
		float sampleW = freezeW, sampleH = freezeH, u0 = 0f, v0 = 0f;
		if (freezeW / (float) Math.max(1, freezeH) > targetAspect) {
			sampleH = freezeH;
			sampleW = freezeH * targetAspect;
			u0 = (freezeW - sampleW) / 2f;
		} else {
			sampleW = freezeW;
			sampleH = freezeW / targetAspect;
			v0 = (freezeH - sampleH) / 2f;
		}
		int sW = Math.max(1, Math.round(sampleW)), sH = Math.max(1, Math.round(sampleH));
		graphics.pose().pushMatrix();
		graphics.pose().scale(sw / (float) sW, sh / (float) sH);
		graphics.blit(RenderPipelines.GUI_TEXTURED, FREEZE_IDS[lv],
				0, 0, u0, v0, sW, sH, freezeW, freezeH, tint);
		graphics.pose().popMatrix();
	}

	/**
	 * 定格巡航底图:**模糊半径由小变大**地渐糊(不是预先糊好一张再靠透明度淡入)。
	 *  - 上屏:与直播做 FREEZE_FADE_MS 交叉淡化,把静态图铺满;
	 *  - 渐糊:档位在 FREEZE_BLUR_RAMP_MS 内从最轻档爬到最重档,相邻两档交叉淡化,
	 *    所以看到的是"画面一点点糊起来",而不是"一张糊图变清楚/变透明"。
	 */
	private void drawFreezeBlurred(GuiGraphicsExtractor graphics, int sw, int sh, long now) {
		if (freezeTextures == null) return;
		if (freezeShowAtMs < 0) {
			drawFreeze(graphics, sw, sh);
			return;
		}
		float t = Math.min(1f, Math.max(0f, (now - freezeShowAtMs) / (float) FREEZE_FADE_MS));
		if (t <= 0f) return;
		float ramp = Math.min(1f, Math.max(0f, (now - freezeShowAtMs) / (float) FREEZE_BLUR_RAMP_MS));
		int nLv = freezeTextures.length;
		float lv = ramp * Math.max(1, nLv - 1);
		int base = (int) Math.floor(lv);
		float frac = lv - base;
		drawFreezeAlpha(graphics, sw, sh, (int) (t * 255f), base);
		if (frac > 0.01f && base + 1 < nLv) {
			drawFreezeAlpha(graphics, sw, sh, (int) (t * frac * 255f), base + 1);
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		renderMask(graphics, mouseX, mouseY, partialTick);
	}

	/**
	 * 遮罩这一层本身的绘制(壁纸 + 黑幕 + 进度)。抽出来是因为 {@link MaskedPause} 要
	 * **先铺这一层、再把自己的菜单画在上面** —— 于是 ESC 时画面是「黑幕 + 菜单」，
	 * 遮罩根本没有离开过屏幕,关掉菜单回到遮罩时逐像素一致,没有割裂感。
	 */
	void renderMask(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		cn.oleda.find.FindConfig gate = OledaFind.config();
		if (gate == null || (!gate.localFullscreenProgress && !gate.localTransitionCamera
				&& !LocalFlightManager.waypointFullscreenForced())) {
			hide();
			return;
		}
		// 定格装配(渲染线程只做纹理装配):后台模糊好的小图在这里装成纹理
		if (readyLevels != null) {
			installFreezeTexture();
		}
		// 捕捉窗:照片未就绪的这 2~4 帧本类一律不画。截图读的是主渲染目标,里面是
		// 上一帧的完整画面(含 GUI),遮罩只要还在画就会被烤进照片——旧版这个判据
		// 算了不用,于是"纯游戏世界照片"里叠进了黑幕,巡航整程再叠一次,世界只剩约 14% 亮。
		// 有上限:读屏卡死/回调不回时不能让遮罩空白到看门狗(到达段整个不画就全黑穿帮)。
		boolean capturing = captureBlank();
		long now = System.currentTimeMillis();
		float alpha;
		if (closing) {
			alpha = fadeOutFrom * (1f - (now - fadeOutAt) / (float) fadeOutDur);
			if (alpha <= 0f) {
				// 淡出完成,此刻才真正关界面(平滑让出画面)
				clearHudOverrides();
				// ⚠ 实例一并作废:还挂在 live 上的话,LocalFlightManager 的每 tick 兜底会把它
				// 重新设回屏幕(它还以为遮罩只是被顶掉了),而它的 render 又立刻关掉自己 ——
				// 于是 mc.gui.screen() 每 tick 开关一次:光标反复释放/抓取、按键分发到幽灵界面。
				// 触发路径是应急降落 → 补给 → 复飞(RESTOCK 完成不经过 reset,见 LocalFlightManager)。
				live = null;
				Minecraft.getInstance().gui.setScreen(null);
				return;
			}
		} else {
			alpha = currentAlpha(now);
			if (!opaque && fadeInAt == 0) fadeInAt = now;
		}
		boolean cine = cinePath();
		FlightCameraDirector.CinePhase cinePhase = cine ? FlightCameraDirector.phase()
				: FlightCameraDirector.CinePhase.IDLE;
		// 整体黑幕透明度:揭示/压黑/去黑走真值;其余半透明峰值
		float peakMul = peakMul();
		int a = (int) (alpha * peakMul * 255f);
		// 纯遮罩模式的四步切换(见 switchAtMs):起飞前全黑只留右下角 loading;
		// 起飞那一刻壁纸满不透明铺到黑幕后面;黑幕渐隐到压暗档把它揭开;渐隐跑完进度条与文字才渐显。
		boolean pureMask = pureMaskMode();
		boolean pastSw = pureMask && pastSwitch(now);
		// 黑幕渐隐跑完的时刻 —— 进度条与文字要等它(用户口径「渐隐到目标透明度,然后进度条和文字渐显」)。
		// ⚠ 只等 **UNOPAQUE_MS 的三分之一**:等满 600ms 会让进度条在「壁纸已经揭开」之后还空一拍
		// 才出现(用户口径 2026-09-26「进度条出来的时机似乎慢了一拍」)。三分之一处开始渐显,
		// 黑幕揭开与文字浮现基本同步,又仍然是「先黑幕动、再文字起」的顺序。
		long revealDoneAt = pastSw ? switchAtMs + UNOPAQUE_MS / 3 : Long.MAX_VALUE;
		// 黑透时刻(进度条的起算点):压黑相位里第一次到真正不透明。之后即使去黑/重新压暗,
		// 这一刻也不再重置 —— 进度条要一直跟着黑幕走,不能因为黑度变了又缩回去。
		if (blackoutDoneAt < 0 && opaque && peakMul >= 1f && alpha >= 0.999f) {
			blackoutDoneAt = now;
		}

		int sw = this.width, sh = this.height;
		float lockT = 1f;
		if (!capturing) {
			if (cine && (cinePhase == FlightCameraDirector.CinePhase.TRAVEL
					|| cinePhase == FlightCameraDirector.CinePhase.ARRIVE_MASK)) {
				// 巡航锁定:镜头钉在拉起终点,直播即静止地图;霜化层按 LOCK_FADE_MS 渐显,
				// 加载与进度文字低速渐显,黑幕同步压暗。到达压黑段组件只留 loading。
				if (lockStartMs < 0) lockStartMs = now;
				lockT = Math.min(1f, Math.max(0f, (now - lockStartMs) / (float) LOCK_FADE_MS));
				if (freezeTextures != null) drawFreezeBlurred(graphics, sw, sh, now);
				// 霜化画在照片**之上**:旧版顺序反了,霜化被照片完全盖住,等于不存在
				int frost = (int) (lockT * 44f);
				if (frost > 0) graphics.fill(0, 0, sw, sh, (frost << 24) | 0xF5F5EB);
				cn.oleda.find.FastArrivalHud.maskTextFade = Math.min(1f, lockT * 1.2f);
				cn.oleda.find.FastArrivalHud.maskLoadingOnly = loadingOnly;
			} else if (cine && cinePhase == FlightCameraDirector.CinePhase.PUSH) {
				// 回归:目的地已加载,直播 + 压暗,零模糊;loading 随揭示渐隐
				cn.oleda.find.FastArrivalHud.maskTextFade = Math.max(0f, Math.min(1f, alpha));
				cn.oleda.find.FastArrivalHud.maskLoadingOnly = loadingOnly;
			} else {
				// 进度条严格**跟在黑屏后面**(用户口径 2026-09-26「先黑屏,再渐显遮罩」):
				//  ① 纯遮罩模式:起飞前一律 0(那一段只该看见黑和右下角 Loading);
				//     起飞后还要等黑幕渐隐跑完(revealDoneAt),进度条与文字才开始渐显;
				//  ② 压黑期(往全黑走)——一律 0;
				//  ③ 没走压黑的普通淡入(全程只是半透明压暗)——按黑度渐显。
				float barT;
				if (pureMask) {
					// 起飞前 0;起飞后还要**等黑幕渐隐跑完**,进度条与文字才开始渐显
					barT = now >= revealDoneAt
							? Math.min(1f, (now - revealDoneAt) / (float) BAR_FADE_MS)
							: 0f;
				} else if (blackoutDoneAt > 0) {
					barT = Math.min(1f, (now - blackoutDoneAt) / (float) BAR_FADE_MS);
				} else if (opaque) {
					barT = 0f;
				} else {
					barT = (alpha - PROGRESS_IN_THRESHOLD) / (1f - PROGRESS_IN_THRESHOLD);
				}
				cn.oleda.find.FastArrivalHud.maskTextFade = Math.max(0f, Math.min(1f, barT));
				cn.oleda.find.FastArrivalHud.maskLoadingOnly = false;
			}
		}
		// 壁纸只走"纯遮罩"路径;运镜流程从黑屏直接进照片,从不画壁纸(也就从不付解码代价)。
		// 纯遮罩模式下,过了切换点(起飞)就**以满不透明**铺到黑幕后面 —— 是「先就位、再被揭开的」,
		// 不跟着渐显(用户口径 2026-09-26「不透明后背景加载到黑色遮罩图层后面」)。
		WallpaperService.Wallpaper activeWall =
				(!cine && !capturing && pastSw && wallpaperPath()) ? wallOrNull() : null;
		if (activeWall != null) {
			float wallCover = Math.min(1f, Math.max(0f,
					(a / 255f) / Math.max(0.05f, PEAK_ALPHA * dimFactor())));
			WallpaperRenderer.drawCover(graphics, activeWall, sw, sh,
					((int) (255f * wallCover) << 24) | 0xFFFFFF);
		}

		// 2) 半透明黑幕(alpha 随淡入/压黑/去黑/重新压暗/淡出;RGB=0 纯黑)
		if (!capturing && a > 2) graphics.fill(0, 0, sw, sh, a << 24);
		renderedBlackAlpha = capturing ? 0 : a;

		// 3) 台阶闪光(〇.9.30,原版签名式暖白闪):拉起/下推台阶脉冲,画在黑幕之上。
		// **必须在进度段之前画**:进度段在非锁定相位会 return,放它后面的话拉起段(EXIT/PULL)
		// 的台阶闪一次都不会出现——而拉起段现在没有黑幕遮挡,闪光正是台阶衔接唯一的掩护。
		if (cine) {
			int flash = (int) (68f * FlightCameraDirector.flashIntensity(partialTick));
			if (flash > 0) graphics.fill(0, 0, sw, sh, (flash << 24) | 0xF5F5EB);
		}
		// Readback captures the main target including GUI. Keep this photographic
		// window empty; transit loading is handled below and is not a capture window.
		if (capturing) return;
		armForceExitHint(now, a);

		// 4) 飞行进度:运镜模式下只在锁定/回归段出现,且**从镜头锁定那一刻**起按
		//    LOCK_FADE_MS 缓慢渐显(用户:进度条应在摄像机动画完成后、机位固定好才起);
		//    非运镜按 localFullscreenProgress 开关(开=底部通栏,关=右上角小面板)
		// 纯遮罩模式 · 起飞前:全黑之上**只留右下角一簇**(状态文字 + Loading 小件)。
		// 全屏通栏、进度条、壁纸、tips 一律不出现 —— 用户口径 2026-09-26:「先黑色遮罩渐显到
		// 不透明,右下角只有 loading 标识,不透明后传送寻路并对准起飞后渐显切换至全屏遮罩加壁纸和进度条」。
		if (pureMask && LocalFlightManager.isPreTakeoff()) {
			// 跟着黑幕一起渐显(黑到一半才出现),黑透后满亮
			float badgeFade = Math.min(1f, Math.max(0f, (alpha - PROGRESS_IN_THRESHOLD) / (1f - PROGRESS_IN_THRESHOLD)));
			FastArrivalHud.drawBlackoutBadge(graphics, this.minecraft, sw, sh, badgeFade, "");
			drawBlackoutStatus(graphics, sw, sh, true, badgeFade, now, a);
			return;
		}
		cn.oleda.find.FindConfig cfg = OledaFind.config();
		boolean cruiseFullscreen = cinePhase == FlightCameraDirector.CinePhase.TRAVEL
				|| cinePhase == FlightCameraDirector.CinePhase.ARRIVE_MASK;
		boolean regress = cinePhase == FlightCameraDirector.CinePhase.PUSH;
		// 运镜开着时,进度条只允许在锁定/回归段出现:ALIGN 窗口 cinePath() 还是假,
		// 若按 cine 分支判断会掉进下面的非运镜路径 → 对准期间进度条先冒出来、点火时又消失、
		// 锁定后再淡入,来回闪。用**配置**而不是运行时 cine 来分流就没这个闪。
		// 点位飞行强制全屏进度条时按非运镜分流(用户口径:默认走全屏进度条而不是 GTA)。
		boolean cineMode = cfg != null && cfg.localTransitionCamera && !LocalFlightManager.waypointFullscreenForced();
		if (cineMode) {
			if (!cruiseFullscreen && !regress) {
				// 收尾段(贴体保持/入体)由揭示负责,这里一律不画:旧版会落到下面这条
				// "起飞黑屏 loading" 分支,而 cineStartAt 是实例字段——遮罩中途被关过、
				// 到达时重建的话它是 -1,首帧 bf 直接取满,loading 扫光满亮度硬弹出。
				FlightCameraDirector.CinePhase cph = FlightCameraDirector.phase();
				if (cph == FlightCameraDirector.CinePhase.ENTER_HOLD
						|| cph == FlightCameraDirector.CinePhase.ENTER) {
					return;
				}
				// 起飞黑屏期(对准压黑 → 抬起镜头开始):只留 loading,黑透渐显、起镜渐隐。
				float bf = takeoffBlackoutFade(now, a);
				if (bf > 0.02f) {
					FastArrivalHud.maskTextFade = bf;
					FastArrivalHud.maskLoadingOnly = true;
					FastArrivalHud.drawFullscreenProgress(graphics, this.minecraft, sw, sh, true);
				}
				drawBlackoutStatus(graphics, sw, sh, false, bf, now, a);
				return;
			}
			float progFade = cruiseFullscreen ? Math.min(1f, lockT * 1.2f) : Math.max(0f, alpha);
			if (progFade <= 0.02f) return;
			FastArrivalHud.maskTextFade = progFade;
		} else if (alpha < PROGRESS_IN_THRESHOLD) {
			return;
		}
		// 到达压黑段:黑幕已全不透明,那条全宽 6px 亮进度条会横在全黑画面上——
		// 需求与注释都写着"到达压黑段组件只留 loading",所以此时只画 loading 扫光。
		boolean barHidden = loadingOnly || a >= 250;
		if (cineMode) {
			// 运镜流程**恒用底部全屏通栏**:旧版走 `cruiseFullscreen || localFullscreenProgress`
			// 判断,而锁定段恒真、回归段为假 → 同一根进度条在 TRAVEL 是底部通栏、到 PUSH 突然
			// 跳到右上角小面板,观感就是"右上角闪一下、底部又闪一下"。
			FastArrivalHud.drawFullscreenProgress(graphics, this.minecraft, sw, sh, barHidden);
		} else if (cfg != null && (cfg.localFullscreenProgress || LocalFlightManager.waypointFullscreenForced())) {
			FastArrivalHud.drawFullscreenProgress(graphics, this.minecraft, sw, sh, false);
		} else {
			FastArrivalHud.drawLocalFlightPanel(graphics, this.minecraft, sw - 335, 6);
		}
	}

	/**
	 * 与 renderBlurredBackground 配对:本类不画任何菜单背景。
	 * （inworld_menu_background 会在世界之上再铺一层 25% 黑;本类 render 本就不调 super,
	 * 这里再显式吞掉一道,防止将来有人加 super 调用时把照片压暗。
	 * 签名照 1.21.11 的 Screen.renderBackground(GuiGraphicsExtractor,int,int,float)。）
	 */
	@Override
	public void extractMenuBackground(GuiGraphicsExtractor graphics) {
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		Minecraft mc = Minecraft.getInstance();
		int key = event.key();
		if (key == InputConstants.KEY_ESCAPE) {
			// ESC = 暂停菜单,但**遮罩不离开屏幕**(见 MaskedPause):菜单画在遮罩之上,
			// 关掉菜单后同一个遮罩实例被接回来,相位没变、画面逐像素一致。
			// (2026-09-26 之前是把遮罩顶掉再靠兜底补回来 —— 用户报「退出遮罩…又恢复了,割裂感太强」。)
			if (mc.player != null) mc.gui.setScreen(new MaskedPause());
			return true;
		}
		if (key == InputConstants.KEY_SPACE) {
			return true;
		}
		if (key == InputConstants.KEY_E) {
			return true;
		}
		// 其余一切按键一律吞掉(屏蔽)
		return true;
	}

	@Override
	public boolean keyReleased(KeyEvent event) {
		return true;
	}

	/** Receives physical key transitions before Screen dispatch, including when the mask is disabled. */
	public static boolean handleAbortKey(int key, int action) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null) return false;
		int jumpKey = bindingValue(mc.options.keyJump);
		int inventoryKey = bindingValue(mc.options.keyInventory);
		if (key != jumpKey && key != inventoryKey) return false;
		boolean triggered = ABORT_CHORD.keyEvent(
				LocalFlightManager.state() != LocalFlightManager.State.IDLE,
				key, jumpKey, inventoryKey, action);
		if (triggered) forceAbortFlight();
		return triggered;
	}

	private static int bindingValue(net.minecraft.client.KeyMapping mapping) {
		if (mapping == null || mapping.isUnbound()) return -1;
		return InputConstants.getKey(mapping.saveString()).getValue();
	}

	private static void forceAbortFlight() {
		Minecraft mc = Minecraft.getInstance();
		LocalFlightManager.State state = LocalFlightManager.state();
		if (state != LocalFlightManager.State.IDLE) {
			LocalFlightManager.forceAbort(mc, "连续按跳跃键+背包键三次强制退出飞行");
		} else {
			dismiss();
		}
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return false; // ESC 行为由 keyPressed 自定义(关遮罩+开菜单)
	}

	@Override
	public boolean isPauseScreen() {
		return false; // 显式非暂停:防单机环境下暂停影响飞行 tick
	}
}
