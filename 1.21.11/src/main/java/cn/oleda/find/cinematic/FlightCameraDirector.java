package cn.oleda.find.cinematic;

import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.phys.Vec3;

/**
 * 飞行运镜导演(完整移植 GrandTeleport mc1_21_11 版的表现层,按长途飞行改写生命周期):
 *
 * 原版是 8 秒瞬移:离体→拉起→横移→下推→入体。我们是分钟级飞行,映射为:
 * EXIT_BODY(12t:视点从眼睛滑到头顶,视角转俯视)→ EXIT_HOLD(10t:头顶保持,原版 bodyGlide)
 * → PULL(39t:三段台阶 13/13/13 + 滑翔 + 抖动 + 闪光 + 音效)
 * → TRAVEL(锁定:镜头钉在拉起终点高空不动,巡航多久钉多久;玩家在远处真实飞行,
 * 起飞点区块由服务端正常下发,镜头不动故画面静止)→ ARRIVE_MASK(350ms 压黑冻结)
 * → PUSH(39t:三段下推)→ ENTER_HOLD(10t:贴体保持)→ ENTER(12t:滑回玩家眼睛,视角还给玩家)
 * → DONE(归还镜头/视角/HUD)。
 *
 * 移植项:台阶高度语义/滑翔 Hermite/缩放抖动/台阶闪光/视角切换/HUD 显隐/原版音效/
 * 地形可见性刷新。不移植:命令拦截/服务端/跨维度/远景兼容(Voxy/DH/Bobby/Iris/
 * Sodium)/自定义音效(商业授权)/配置文件(用自家两开关代替)/玩家冻结(起飞段本来就按住玩家)。
 *
 * 高度 60/40/20(与 GrandTeleport 默认三段一致;台阶语义/滑翔/抖动与原版一致)。
 * 驱动来自 LocalFlightManager.tick(客户端主线程,每 tick 调一次 tick())。
 */
public final class FlightCameraDirector {

	public enum CinePhase { IDLE, EXIT_BODY, EXIT_HOLD, PULL, TRAVEL, ARRIVE_MASK, PUSH, ENTER_HOLD, ENTER, DONE }

	/**
	 * 离体/入体各 12t,贴体保持各 10t,拉起/下推各 49t。
	 * GT 逐行实证:getPullStartTick=22 → getTravelStartTick=71,即拉起段 49 拍。
	 * 旧版是 39(13/13/13),**少了一段**:GT 的第三段是 23 拍(13/13/23)。
	 * 注意第三段是**一整段 23 拍连续滑翔**(GT pullAltitude 末段 = departingFinalAltitude(60, ft, 48, 71)),
	 * 不是"13 拍滑翔 + 10 拍静止"——后者会在定格前留出一段可见的空期。
	 */
	public static final int EXIT_BODY_TICKS = 12;
	public static final int BODY_HOLD_TICKS = 10;
	public static final int PULL_TICKS = 49;
	public static final int PUSH_TICKS = 49;
	public static final int ENTER_BODY_TICKS = 12;
	/** 拉起段三段边界(GT getPullStageTick 22/35/48,相对 0/13/26)。 */
	public static final int PULL_PUSH_STAGE_1 = 13;
	public static final int PULL_PUSH_STAGE_2 = 26;
	/** 下推段三段边界(GT getPushStageTick,相对 23/36)——与拉起**不对称**,GT 原样:
	 *  下推首段多含 10 拍 PRE_PUSH_WAIT(60.5→60 滑完再平飞到第 23 拍才跳下一段)。 */
	public static final int PUSH_STAGE_1 = 23;
	public static final int PUSH_STAGE_2 = 36;
	/** 到达压黑幕时长:镜头切到目的地后短暂冻结再下推(GT prePush 保持语义,黑屏不宜拖长)。 */
	public static final long ARRIVE_MASK_MS = 350;
	/** 三段高度(与 GrandTeleport 默认一致:20/40/60)。 */
	public static final double HIGH_ALTITUDE = 60.0;
	public static final double MID_ALTITUDE = 40.0;
	public static final double LOW_ALTITUDE = 20.0;
	/** 离体高度/台阶滑翔增量(原版 bodyCameraHeight/bodyGlide/zoomGlide)。 */
	public static final double BODY_CAMERA_HEIGHT = 6.0;
	public static final double STAGE_GLIDE_HEIGHT = 0.5;
	/** 俯视角度。 */
	public static final float TOP_DOWN_PITCH = 90.0f;

	/**
	 * 镜头动画的终点高度(相对起飞点脚底):锁定机位就钉在这里。
	 * 起飞流程据此判断"玩家是否已越过动画高度",越过才起镜——镜头从第 0 帧起就
	 * 在玩家下方且俯视 90°,所以永远不会拍到玩家本体。
	 */
	public static double animationAltitude() {
		return HIGH_ALTITUDE + STAGE_GLIDE_HEIGHT;
	}

	/** 当前那一帧的完整姿态(不触发诊断日志);未接管返回 null。 */
	public static Frame lockedCameraPose() {
		return computeFrame(0f);
	}

	/**
	 * 是否将**本机渲染的玩家本体**钉在起飞点；固定期间使用静止姿态。
	 *
	 * 起因(用户 2026-09-13):起飞后玩家一瞬间上天、飞走了,而镜头留在起飞点高空俯视——
	 * 画面里空无一人,很割裂。GT 不存在这个问题(它是 8 秒瞬移,相机和玩家始终同处一地),
	 * 所以我们反过来做:让玩家**在本机照常渲染**,只将渲染位置钉回起飞点并恢复静止姿态；
	 * EMF 的自定义模型在固定窗口内临时退回原版模型，避免它继续读取远端飞行中的激流/滑翔姿态。
	 *
	 * **纯客户端表现**:只改渲染状态,不碰实体坐标、不碰任何发包,服务端视角完全不变。
	 * 只钉升起+锁定段;到达段(PUSH/ENTER 起)相机已经在目的地、玩家本体就在那儿,正常渲染。
	 */
	public static boolean shouldPinLocalPlayerModel() {
		CinePhase p = phase;
		if (p == CinePhase.EXIT_HOLD || p == CinePhase.PULL || p == CinePhase.TRAVEL) return true;
		// EXIT_BODY 的前 4 拍镜头还嵌在玩家头部几何里(起点就是眼位),钉住只会看到自己头骨内壁;
		// 从第 5 拍起镜头已升到头顶之上——**这时模型必须已经在那儿**,不能等到 EXIT_HOLD 才冒出来
		// (用户要求"GT 动画开始前就加载好",指的就是这个:镜头一能看见起飞点,人就得站在那儿)。
		return p == CinePhase.EXIT_BODY && phaseTicks >= 4;
	}

	/** 钉住时用的渲染脚底坐标;未钉住返回 null。 */
	public static Vec3 pinnedPlayerPos() {
		return shouldPinLocalPlayerModel() ? anchorFeet : null;
	}

	/** 起飞时记录的朝向，用于无 EMF 时保持原有站立模型朝向。 */
	public static float pinnedPlayerYaw() {
		return anchorYaw;
	}

	/** 一帧镜头:世界坐标 + 朝向。 */
	public record Frame(Vec3 pos, float yaw, float pitch) {
	}

	private static volatile CinePhase phase = CinePhase.IDLE;
	/** 本段 tick(进段清零)。 */
	private static int phaseTicks;
	private static long phaseEnterMs;
	private static Vec3 anchorFeet;
	private static Vec3 anchorEye;
	private static float anchorYaw;
	private static float anchorPitch;
	private static Vec3 destFeet;
	private static Vec3 enterEye;
	private static float enterYaw;
	private static float enterPitch;
	/** 本段是否 GTA 多段(每段起飞/回归快照一次,中途改开关不影响本段)。 */
	private static boolean gtaSegment;
	// 镜头外设存档(只在接管期间持有,归还即清;HUD 经 CineHud 按版本适配)。
	private static boolean lensOn;
	private static boolean hudHiddenYet;
	private static CameraType savedCameraType;
	private static boolean savedSmartCull;
	private static int lastSectionX = Integer.MIN_VALUE;
	private static int lastSectionZ = Integer.MIN_VALUE;

	private FlightCameraDirector() {
	}

	/**
	 * 本段镜头动画的锁定高度(相对锚点脚底)。默认 {@link #animationAltitude()};
	 * 起飞点过高时由调用方压低——判据与镜头高度必须同源,否则会出现"判据已触发、
	 * 镜头却还要爬到玩家上方"的错位,而那正好把玩家拍进画面。
	 */
	private static double lockAlt = HIGH_ALTITUDE + STAGE_GLIDE_HEIGHT;

	/**
	 * 抖动时钟原点(GT 是**全局绝对拍**,不是相位相对拍)。
	 * GT: `frameTick = ticks + tickProgress`,同一个单调时钟喂给 pullFrame/topDownFrame/travelFrame/pushFrame,
	 * 再进 zoomShake 的 `t × 0.105` 与 `t × 0.052 + 1.6`。GT 的拉起段从 abs 22 起、下推段从 abs 111 起,
	 * 所以两段播放的是**不同的波形**。我们原先传相位相对拍(两段都从 0 起手),拉段的摆动与 GT
	 * 有 22 拍的固定相位差,而且拉段与推段成了同一段运动。
	 * 常量直接取 GT 自己的 getPullStartTick() 与 getTravelStartTick()+travelTicks 默认值。
	 */
	private static final float SHAKE_ORIGIN_PULL = 22f;
	private static final float SHAKE_ORIGIN_PUSH = 111f;

	/** 起飞:保存视角/HUD/剔除状态并切运镜配置,镜头开始离体拉起(玩家原地等,不点火)。 */
	public static void startAscent(Vec3 feet, double eyeY, float yaw, float pitch, Vec3 dest, boolean gta) {
		startAscent(feet, eyeY, yaw, pitch, dest, HIGH_ALTITUDE + STAGE_GLIDE_HEIGHT, gta);
	}

	/** 起飞(可压低锁定高度):lockAltAboveAnchor 见 {@link #lockAlt}。 */
	public static void startAscent(Vec3 feet, double eyeY, float yaw, float pitch, Vec3 dest,
			double lockAltAboveAnchor, boolean gta) {
		Minecraft mc = Minecraft.getInstance();
		double full = HIGH_ALTITUDE + STAGE_GLIDE_HEIGHT;
		lockAlt = Math.max(BODY_CAMERA_HEIGHT + 1.0, Math.min(full, lockAltAboveAnchor));
		anchorFeet = feet;
		anchorEye = new Vec3(feet.x, eyeY, feet.z);
		anchorYaw = yaw;
		anchorPitch = pitch;
		destFeet = dest;
		gtaSegment = gta;
		enterEye = null;
		phaseTicks = 0;
		hudHiddenYet = false;
		phaseEnterMs = System.currentTimeMillis();
		saveLens(mc);
		if (mc != null) {
			mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
			mc.smartCull = false;
			if (mc.levelRenderer != null) mc.levelRenderer.needsUpdate();
		}
		markSection(feet);
		logEnvironmentFacts(mc);
		phase = CinePhase.EXIT_BODY;
	}

	/**
	 * 每趟起飞打一行环境事实,用来判定"帧数到底被什么限制"。
	 *
	 * **自适应**:这里只**报告事实**,不对任何 mod 做特殊处理——没装这些 mod 的玩家
	 * 看到的是一串 false,行为与本行存在之前完全一致。之所以要报,是因为"渲染循环帧率"
	 * 与"屏幕实际刷新率"是两个量,前者再高,眼睛看到的更新率上限也是后者。
	 */
	private static void logEnvironmentFacts(Minecraft mc) {
		try {
			StringBuilder sb = new StringBuilder("[Oleda][env] ");
			if (mc != null && mc.getWindow() != null) {
				sb.append("屏幕刷新率=").append(mc.getWindow().getRefreshRate()).append("Hz ");
				sb.append("窗口=").append(mc.getWindow().getWidth()).append('x')
						.append(mc.getWindow().getHeight()).append(' ');
			}
			if (mc != null && mc.options != null) {
				sb.append("vsync=").append(mc.options.enableVsync().get()).append(' ');
				sb.append("帧率上限=").append(mc.options.framerateLimit().get()).append("(=260 即无限制) ");
				sb.append("GUI缩放=").append(mc.options.guiScale().get()).append(' ');
				sb.append("有效视距=").append(mc.options.getEffectiveRenderDistance()).append(' ');
			}
			for (String id : new String[]{"dynamic_fps", "modernui", "chunksfadein",
					"camerautils", "zoomify", "lambdynlights", "iris", "sodium"}) {
				try {
					sb.append(id).append('=')
							.append(net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded(id))
							.append(' ');
				} catch (RuntimeException ignored) {
				}
			}
			System.out.println(sb);
		} catch (RuntimeException ignored) {
			// 诊断失败绝不能影响起飞
		}
	}

	/** 巡航跟拍输入:管理器在 FLY 段每 tick 调一次(玩家脚底)。镜头锁定不再跟随,朝向保持起飞值。 */
	public static void updateFollow(Vec3 feet, float yaw) {
		// 地形刷新跟的是**相机当前那一帧的位置**:平静模式相机钉在起飞点(section 永不变,
		// 一次都不刷);GTA 模式相机在平飞,走到哪刷到哪——与 GT CameraMixin 每帧刷新同义。
		Frame cur = computeFrame(0f);
		Vec3 camRef = cur != null ? cur.pos() : anchorFeet;
		if (camRef == null) return;
		int sx = (int) Math.floor(camRef.x / 16.0);
		int sz = (int) Math.floor(camRef.z / 16.0);
		if (lastSectionX == Integer.MIN_VALUE) {
			lastSectionX = sx;
			lastSectionZ = sz;
			return;
		}
		if (Math.abs(sx - lastSectionX) >= 4 || Math.abs(sz - lastSectionZ) >= 4) {
			lastSectionX = sx;
			lastSectionZ = sz;
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.levelRenderer != null) mc.levelRenderer.needsUpdate();
		}
	}

	/** 每 tick 推进(管理器 tick 里调用):段流转 + 台阶音效。 */
	public static void tick() {
		CinePhase p = phase;
		if (p == CinePhase.IDLE || p == CinePhase.DONE) return;
		phaseTicks++;
		Minecraft mc = Minecraft.getInstance();
		// 帧数:锁定巡航且定格照片**已完全铺满**时才开智能剔除——照片有 400ms 交叉淡化,
		// 淡化期间底下的世界还看得见,此刻开剔除会让地形跳变。照片没拍成时判据为假,
		// 行为退回原样(剔除全程关闭)。
		setWorldCulling(p == CinePhase.TRAVEL
				&& cn.oleda.find.localflight.TakeoffMask.isFreezeFullyShown());
		switch (p) {
			case EXIT_BODY -> {
				if (phaseTicks == 1) playBodySound(mc, false);
				if (phaseTicks >= 8 && !hudHiddenYet) {
					CineHud.hide(mc);
					hudHiddenYet = true;
				}
				if (phaseTicks >= EXIT_BODY_TICKS) enterPhase(CinePhase.EXIT_HOLD);
			}
			case EXIT_HOLD -> {
				if (phaseTicks >= BODY_HOLD_TICKS) enterPhase(CinePhase.PULL);
			}
			case PULL -> {
				playStepSound(mc, phaseTicks, false);
				if (phaseTicks >= PULL_TICKS) {
					enterPhase(CinePhase.TRAVEL);
					playTravelSound(mc);
					// 全程藏 HUD(与 GrandTeleport 一致,到达 DONE 才归还);聊天靠遮罩进度面板,不单独恢复
				}
			}
			case TRAVEL -> { /* 等管理器点火/到达:跟拍由 updateFollow 喂 */ }
			case ARRIVE_MASK -> {
				if (System.currentTimeMillis() - phaseEnterMs >= ARRIVE_MASK_MS) {
					enterPhase(CinePhase.PUSH);
					CineHud.hide(mc);
				}
			}
			case PUSH -> {
				playStepSound(mc, phaseTicks, true);
				if (phaseTicks >= PUSH_TICKS) {
					snapshotEnterTarget(mc);
					enterPhase(CinePhase.ENTER_HOLD);
				}
			}
			case ENTER_HOLD -> {
				// GT 的第 6 声台阶音落在 getEnterHoldStartTick(),与第 6 次闪光同帧。
				if (phaseTicks == 1) playStepSound(mc, 1, false);
				if (phaseTicks >= BODY_HOLD_TICKS) enterPhase(CinePhase.ENTER);
			}
			case ENTER -> {
				// GT 的入体音在 enterStartTick,即**镜头开始向眼睛下滑的那一帧**;
				// 旧版放在 ENTER_HOLD 首拍,比镜头的实际动作早 9 拍(450ms)。
				if (phaseTicks == 1) playBodySound(mc, true);
				if (phaseTicks >= ENTER_BODY_TICKS) {
					enterPhase(CinePhase.DONE);
					restoreLens(mc);
				}
			}
			default -> { }
		}
	}

	/** 拉起是否完成(管理器据此点火进巡航)。EXIT+PULL 走完才算数。 */
	public static boolean isAscentDone() {
		return phase == CinePhase.TRAVEL;
	}

	/** 到达:黑幕压不透明 + 镜头准备回归(先冻结 350ms,再切机位下推)。 */
	public static void startArrival(Vec3 playerFeet, boolean gta) {
		Minecraft mc = Minecraft.getInstance();
		if (!lensOn) saveLens(mc);
		if (mc != null && mc.player != null) anchorYaw = mc.player.getYRot();
		destFeet = playerFeet;
		gtaSegment = gta;
		enterPhase(CinePhase.ARRIVE_MASK);
		phaseEnterMs = System.currentTimeMillis();
		// 机位刚整体挪到目的地:强制重算可见性/遮挡图,否则黑幕下这块地形不会被编译出来,
		// 揭晓时看到的是空洞。用户要的"不透明期间加载新地形的回归镜头"就靠这一下。
		if (mc != null && mc.levelRenderer != null) mc.levelRenderer.needsUpdate();
		markSection(playerFeet);
	}

	public static boolean isDone() {
		return phase == CinePhase.DONE;
	}

	/** 是否正在接管镜头(EXIT 到 ENTER)。 */
	public static boolean active() {
		CinePhase p = phase;
		return p != CinePhase.IDLE && p != CinePhase.DONE;
	}

	public static CinePhase phase() {
		return phase;
	}

	/**
	 * 当前帧(渲染 partialTick 传入,动画连续不抖);不接管时返回 null。
	 * TRAVEL 锁定在拉起终点高空(起飞点不动,巡航多久钉多久)。
	 */
	public static Frame currentFrame(float partial) {
		if (anchorFeet == null) return null;
		Frame frame = computeFrame(partial);
		// 诊断打的是**真正被推给相机的那一帧**(不是另算的派生值),否则日志证明不了任何事
		if (frame != null) logFlightDiagnostics(phase, frame);
		return frame;
	}

	/** 帧计算本体(不打印诊断,供 currentFrame 使用)。 */
	private static Frame computeFrame(float partial) {
		CinePhase p = phase;
		if (anchorFeet == null) return null;
		float ft = phaseTicks + partial;
		boolean gta = gtaSegment;
		if (p == CinePhase.EXIT_BODY) {
			float c = Math.min(1f, ft / EXIT_BODY_TICKS);
			Vec3 pos = lerp(anchorEye, anchorFeet.add(0, BODY_CAMERA_HEIGHT, 0), CineMath.smoothStep(c));
			// 起镜时玩家已经在动画高度之上(起飞流程保证),所以绝对不能让镜头往上抬——
			// 俯仰角正数=向下,这里把起飞时的俯仰钳到 0 以上,首帧不会朝上看见玩家本体。
			float startPitch = Math.max(0f, anchorPitch);
			float pitch = CineMath.lerpFloat(startPitch, TOP_DOWN_PITCH, CineMath.bodyLookProgress(c));
			return new Frame(pos, anchorYaw, pitch);
		}
		if (p == CinePhase.EXIT_HOLD) {
			float c = Math.min(1f, ft / BODY_HOLD_TICKS);
			Vec3 pos = anchorFeet.add(0, BODY_CAMERA_HEIGHT + c * STAGE_GLIDE_HEIGHT, 0);
			return new Frame(pos, anchorYaw, TOP_DOWN_PITCH);
		}
		if (p == CinePhase.PULL) {
			// GT pullFrame:startFeet + pullAltitude(ft),俯视 + 缩放抖动。不抹平、不缩放。
			// 平静模式只去掉抖动(shake 内部自会跳过),**高度曲线两种模式都是 GT 的阶梯**——
			// 旧版平静模式走的是自创的 0→60 连续斜坡,那是当时"与 GT 不像"最直接的一条。
			return shake(anchorFeet.add(0, pullAltitude(ft), 0), anchorYaw, TOP_DOWN_PITCH,
					SHAKE_ORIGIN_PULL + ft, gta);
		}
		if (p == CinePhase.TRAVEL) {
			// 锁定机位 = **拉起动画的最后一帧**(含那一刻的抖动偏移),而不是"回正到精确 90°"。
			// 用户实飞反馈:前一刻 GT 还在晃、下一秒直接归正进入模糊,那个回正台阶很难受。
			// 取末帧当锁定帧之后,拉起末帧与锁定帧逐字节相同 → 没有台阶,且定格照片正是在
			// 这一机位拍的,取景天然一致。锁定期间 ft 是常量,所以画面依然是静止的。
			//
			// 注:GT 的 travelFrame 是**真的从起点平飞到目的地**(20~60 拍,最高 30 格/拍)。
			// 那条路走不通:我们是分钟级飞行,镜头全程 250m/s 平飞意味着地形每帧全量真渲染,
			// 实测帧数明显不够,而且定格照片/模糊那套也就没有意义了。曲线保留在
			// CineMath.travelEaseProgress 里,将来若要"平飞模式"直接接上即可。
			return shake(anchorFeet.add(0, pullAltitude(PULL_TICKS), 0),
					anchorYaw, TOP_DOWN_PITCH, SHAKE_ORIGIN_PULL + PULL_TICKS, gtaSegment);
		}
		if (p == CinePhase.ARRIVE_MASK) {
			// 压黑期内相机就落在**目的地**高空:此时黑幕已全不透明(APPROACH 起就压黑,
			// 早在此前黑透),切机位不被看见;而目的地区块此刻已加载(玩家就在那儿),
			// 于是新地形在黑幕下完成渲染——这就是用户要的"不透明期间加载新地形的回归镜头"。
			// 顺带消掉旧版 ARRIVE_MASK→PUSH 的整段飞行距离瞬移(旧版这里还返回起飞点锚)。
			Vec3 base = destFeet != null ? destFeet : anchorFeet;
			return new Frame(base.add(0, HIGH_ALTITUDE + STAGE_GLIDE_HEIGHT, 0), anchorYaw, TOP_DOWN_PITCH);
		}
		if (p == CinePhase.PUSH) {
			if (destFeet == null) return null;
			// GT pushFrame:getArrivalCameraFeet + pushAltitude(ft)。高度曲线两模式同样都是 GT 阶梯。
			return shake(destFeet.add(0, pushAltitude(ft), 0), anchorYaw, TOP_DOWN_PITCH,
					SHAKE_ORIGIN_PUSH + ft, gta);
		}
		if (p == CinePhase.ENTER_HOLD) {
			// GT enterBodyHoldFrame:bodyCameraHeight + (1-progress)*bodyGlideHeight(6.5→6),
			// 从 PUSH 末帧的 +20 瞬跳下来——GT 原样如此,闪光脉冲盖在跳变处。
			float c = Math.min(1f, ft / BODY_HOLD_TICKS);
			return new Frame(destFeet.add(0, BODY_CAMERA_HEIGHT + (1f - c) * STAGE_GLIDE_HEIGHT, 0),
					anchorYaw, TOP_DOWN_PITCH);
		}
		if (p == CinePhase.ENTER) {
			float c = Math.min(1f, ft / ENTER_BODY_TICKS);
			Vec3 eye = enterEye != null ? enterEye : destFeet.add(0, 1.6, 0);
			Vec3 pos = lerp(destFeet.add(0, BODY_CAMERA_HEIGHT, 0), eye, CineMath.smoothStep(c));
			float yaw = CineMath.lerpDegrees(anchorYaw, enterYaw, CineMath.bodyLookProgress(c));
			float pitch = CineMath.lerpFloat(TOP_DOWN_PITCH, enterPitch, CineMath.bodyLookProgress(c));
			return new Frame(pos, yaw, pitch);
		}
		return null;
	}

	/**
	 * 台阶闪光强度(暖白全屏,由 TakeoffMask 画在最上层):拉起/下推台阶脉冲 + 入体脉冲。
	 * 关 GTA 多段时无闪光( calm 直达模式)。
	 */
	public static float flashIntensity(float partial) {
		if (!gtaSegment || !active()) return 0f;
		float ft = phaseTicks + partial;
		float v = 0f;
		if (phase == CinePhase.PULL) {
			v = Math.max(v, CineMath.pulseAfter(ft, 0f));
			v = Math.max(v, CineMath.pulseAfter(ft, PULL_PUSH_STAGE_1));
			v = Math.max(v, CineMath.pulseAfter(ft, PULL_PUSH_STAGE_2));
		} else if (phase == CinePhase.PUSH) {
			// GT getPushStageTick 相对 23/36(与拉起不对称)
			v = Math.max(v, CineMath.pulseAfter(ft, PUSH_STAGE_1));
			v = Math.max(v, CineMath.pulseAfter(ft, PUSH_STAGE_2));
		} else if (phase == CinePhase.ENTER_HOLD) {
			// GT 第六次脉冲在贴体保持的**第一拍**(旧版写 ft=10,而那一段只渲染 [0,10),永不触发)
			v = Math.max(v, CineMath.pulseAfter(ft, 0f));
		}
		return v;
	}

	/** 玩家手动关遮罩:立即归还镜头与外设(飞行继续,到达会重新 startArrival)。 */
	public static void release() {
		restoreLens(Minecraft.getInstance());
		phase = CinePhase.IDLE;
	}

	/**
	 * 手动关罩柔和归还:经 ENTER 段滑回玩家眼睛,避免高空俯视一帧切回。
	 * 飞行继续,到达会重新 startArrival。
	 */
	public static void softRelease() {
		Minecraft mc = Minecraft.getInstance();
		if (!active() || mc == null || mc.player == null) {
			release();
			return;
		}
		var p = mc.player;
		destFeet = new Vec3(p.getX(), p.getY(), p.getZ());
		snapshotEnterTarget(mc);
		enterPhase(CinePhase.ENTER);
	}

	/** 流程中断/复位:归还镜头与外设并清锚点。 */
	public static void reset() {
		restoreLens(Minecraft.getInstance());
		phase = CinePhase.IDLE;
		phaseTicks = 0;
		lockAlt = HIGH_ALTITUDE + STAGE_GLIDE_HEIGHT;
		anchorFeet = null;
		anchorEye = null;
		destFeet = null;
		enterEye = null;
	}

	// ── 内务 ──

	/** 抖动诊断上一次打印时刻(每帧调用,节流 1s)。 */
	private static long diagAt;
	/** 上一帧时刻 + 本统计窗口内的帧时间样本(ms)。
	 *  只看"最差"分不出"一直快"和"偶尔尖峰",所以存全部样本算中位数/p99/超时帧数。 */
	private static long diagLastFrameAt;
	private static final java.util.ArrayList<Long> diagIntervals = new java.util.ArrayList<>();

	/**
	 * 智能剔除开关(带状态比对,不重复触发 needsUpdate)。
	 * 接管期间默认关(避免相机高速移动时地形被剔除得跳变),只有"世界完全看不见"的
	 * 锁定巡航段临时打开——那里屏幕只有一张静态照片,再画世界纯属浪费。
	 */
	public static void setWorldCulling(boolean cull) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.smartCull == cull) return;
		mc.smartCull = cull;
		if (mc.levelRenderer != null) mc.levelRenderer.needsUpdate();
	}

	/**
	 * 抖动诊断:每 1s 打一行,记录**这一秒实际被推到屏幕上的状态**——
	 * 相位/机位/朝向/玩家位置/帧率 + 遮罩黑度与照片是否上屏。
	 *
	 * 注意别把这个日志当成"相机在抖"的判据:机位是常量帧构造出来的,它本来就该恒定。
	 * 它的用处是**证伪**——若机位恒定、而帧率在掉、或遮罩黑度/照片状态在跳,
	 * 那用户看到的"抖"来自画面层(帧率、照片重装、黑度跳变)而不是相机坐标。
	 */
	private static void logFlightDiagnostics(CinePhase p, Frame frame) {
		// 2026-09-19:诊断日志默认关(与 FlightController.DEBUG 同一开关)——此前每秒无条件
		// stdout 打机位/相位/帧率,属调参遥测外泄面。排查抖动用 -Dfinderlite.flightDebug=true 打开。
		if (!cn.oleda.find.localflight.FlightController.DEBUG) return;
		long now = System.currentTimeMillis();
		// 逐帧累计帧时间样本:平均 fps 抹掉了卡顿,分布才看得见。
		if (diagLastFrameAt > 0) {
			long d = now - diagLastFrameAt;
			if (d < 2000L && diagIntervals.size() < 4096) diagIntervals.add(d);
		}
		diagLastFrameAt = now;
		if (now - diagAt < 1000L) return;
		diagAt = now;
		int frames = diagIntervals.size();
		long worst = 0, p99 = 0, median = 0;
		int over20 = 0, over50 = 0;
		if (frames > 0) {
			java.util.ArrayList<Long> sorted = new java.util.ArrayList<>(diagIntervals);
			java.util.Collections.sort(sorted);
			median = sorted.get(frames / 2);
			p99 = sorted.get(Math.min(frames - 1, (int) (frames * 0.99)));
			worst = sorted.get(frames - 1);
			for (long v : sorted) {
				if (v > 20L) over20++;
				if (v > 50L) over50++;
			}
		}
		diagIntervals.clear();
		Minecraft mc = Minecraft.getInstance();
		Vec3 player = mc != null && mc.player != null
				? new Vec3(mc.player.getX(), mc.player.getY(), mc.player.getZ()) : null;
		String mask = "-";
		try {
			mask = "alpha=" + fmt3(cn.oleda.find.localflight.TakeoffMask.debugAlpha())
					+ " photo=" + cn.oleda.find.localflight.TakeoffMask.hasFreeze()
					+ " armed=" + cn.oleda.find.localflight.TakeoffMask.isCapturing();
		} catch (RuntimeException ignored) {
		}
		System.out.println("[Oleda][cam] phase=" + p + " ft=" + phaseTicks
				+ " 机位=(" + fmt3(frame.pos().x) + "," + fmt3(frame.pos().y) + "," + fmt3(frame.pos().z) + ")"
				+ " yaw=" + fmt3(frame.yaw()) + " pitch=" + fmt3(frame.pitch())
				+ (player == null ? "" : " 玩家Y=" + fmt3(player.y))
				+ " 遮罩[" + mask + "]"
				+ " 帧=" + frames + "/s 中位=" + median + "ms p99=" + p99 + "ms 最差=" + worst + "ms"
				+ " >20ms:" + over20 + " >50ms:" + over50
				+ " fps=" + (mc == null ? -1 : mc.getFps())
				// 判"被上限卡住"还是"渲染太重":上限(setMaxFps/vsync)、窗口是否聚焦
				// (失焦会被 inactivityFpsLimit 限到 60)、当前视距与剔除状态
				+ (mc == null ? "" : " 上限=" + mc.options.framerateLimit().get()
						+ " vsync=" + mc.options.enableVsync().get()
						+ " 聚焦=" + mc.isWindowActive()
						+ " 视距=" + mc.options.getEffectiveRenderDistance()
						+ " 剔除=" + mc.smartCull));
	}

	private static String fmt3(double v) {
		return String.format(java.util.Locale.ROOT, "%.3f", v);
	}

	private static void enterPhase(CinePhase next) {
		phase = next;
		phaseTicks = 0;
		phaseEnterMs = System.currentTimeMillis();
	}

	private static Vec3 lerp(Vec3 a, Vec3 b, float t) {
		float x = CineMath.clamp01(t);
		return new Vec3(a.x + (b.x - a.x) * x, a.y + (b.y - a.y) * x, a.z + (b.z - a.z) * x);
	}

	/**
	 * 抖动包络。分相位处理:
	 *
	 * 拉起段(PULL):末 10 拍**完全无抖动**——定格照片就是在 PULL 结束那一刻拍的,
	 * 那两下摆动会正好糊在用户眼前(实测俯仰偏移到 −0.91°,肉眼可辨)。再往前 10 拍
	 * 平滑收到 0,避免"一帧硬停"变成另一种台阶。前 2/3 段的抖动全部保留(GT 原样)。
	 *
	 * 下推段(PUSH):维持"末 10 拍平滑收 0"。
	 */
	private static float shakeEnvelope(float frameTick) {
		// GT 四个调用点全部硬编码包络 1.0,整段动画没有任何一路收包络。
		// (曾经给拉起/下推末段收过包络,结果是"还在晃 → 突然停稳"的台阶,已全部撤销。)
		return 1f;
	}

	private static Frame shake(Vec3 pos, float yaw, float pitch, float frameTick, boolean gta) {
		if (!gta) return new Frame(pos, yaw, pitch);
		float[] s = CineMath.zoomShake(frameTick, shakeEnvelope(frameTick));
		float sy = yaw + s[0];
		float sp = pitch + s[1];
		if (sp < -90f) sp = -90f;
		if (sp > 90f) sp = 90f;
		return new Frame(pos, sy, sp);
	}

	static double pullAltitude(float frameTick) {
		// 与 GrandTeleport 逐式一致(departingAltitude,三段基准 20/40/60,glide 0.5):
		// 每段停在本段高度、逐帧滑 0.5 格,**段与段之间是瞬跳**——那正是 GT 的招牌观感,
		// 台阶闪光脉冲就画在跳变处。绝不要"抹平"成连续爬升:那会消掉 GT 的特征本身。
		// 跳变量 +13.5 / +19.5 / +19.5,与 GT 逐项相同。
		if (frameTick < PULL_PUSH_STAGE_1) {
			return LOW_ALTITUDE + CineMath.glideBetween(frameTick, 0f, PULL_PUSH_STAGE_1, false) * STAGE_GLIDE_HEIGHT;
		}
		if (frameTick < PULL_PUSH_STAGE_2) {
			return MID_ALTITUDE + CineMath.glideBetween(frameTick, PULL_PUSH_STAGE_1, PULL_PUSH_STAGE_2, false) * STAGE_GLIDE_HEIGHT;
		}
		// 第三段是**一整段 23 拍滑翔**,不是"13 拍滑翔 + 10 拍平飞保持"。
		// GT 实证:pullAltitude 的末段是 departingFinalAltitude(60, ft, thirdStage=48,
		// pullEnd=getPullMotionEndTick()=71) —— 滑翔窗口 [48,71] = 23 拍。
		// 我先前误按 getPullEndTick()=61 把它截成 13 拍 + 10 拍静止,那段静止就是用户看到的"空期"。
		return (lockAlt - STAGE_GLIDE_HEIGHT)
				+ CineMath.glideBetween(frameTick, PULL_PUSH_STAGE_2, PULL_TICKS, true) * STAGE_GLIDE_HEIGHT;
	}

	static double pushAltitude(float frameTick) {
		// GT arrivingAltitude,与拉起镜像但**边界不对称**(GT getPushStageTick 相对 23/36):
		// 首段 60.5→60 滑完(13 拍)后平飞保持到第 23 拍,再瞬跳 40.5、瞬跳 20.5。
		if (frameTick < PUSH_STAGE_1) {
			return HIGH_ALTITUDE + (1.0 - CineMath.glideBetween(frameTick, 0f, PULL_PUSH_STAGE_1, false)) * STAGE_GLIDE_HEIGHT;
		}
		if (frameTick < PUSH_STAGE_2) {
			return MID_ALTITUDE + (1.0 - CineMath.glideBetween(frameTick, PUSH_STAGE_1, PUSH_STAGE_2, false)) * STAGE_GLIDE_HEIGHT;
		}
		return LOW_ALTITUDE + (1.0 - CineMath.glideBetween(frameTick, PUSH_STAGE_2, PUSH_TICKS, false)) * STAGE_GLIDE_HEIGHT;
	}

	/**
	 * 台阶音效。GT 的六个锚点(isCameraStepSoundTick)是:
	 *   拉起段 abs 22 / 35 / 48(= 我们 PULL 的 ft 0/13/26)
	 *   下推段 abs 134 / 147(= 我们 PUSH 的 ft 23/36)
	 *   贴体保持起点 abs 160(见 playEnterHoldSound)
	 * **下推段起点没有音**(GT 如此);旧版在这里多响了一声,而"镜头砸进身体"那一拍没声音。
	 * phaseTicks 在 tick() 顶部先自增,所以"第 0 拍"对应 tick==1。
	 */
	private static void playStepSound(Minecraft mc, int tick, boolean push) {
		if (mc == null) return;
		int s1 = push ? PUSH_STAGE_1 : PULL_PUSH_STAGE_1;
		int s2 = push ? PUSH_STAGE_2 : PULL_PUSH_STAGE_2;
		if (push) {
			if (tick != s1 + 1 && tick != s2 + 1) return; // 起点不响
		} else if (tick != 1 && tick != s1 + 1 && tick != s2 + 1) {
			return;
		}
		// GT 的 forUI(sound, pitch, volume) 音量会再乘 GtaLikeTeleportConfig.minecraftSoundVolume=0.5,
		// 所以台阶音在 GT 里的实际音量是 0.86×0.5=0.43;我们原先直接给 0.86 = **响一倍**。
		mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.RESPAWN_ANCHOR_CHARGE, 1.0f, 0.43f));
	}

	private static void playTravelSound(Minecraft mc) {
		if (mc == null) return;
		mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.PORTAL_TRIGGER, 1.0f, 0.24f));
	}

	private static void playBodySound(Minecraft mc, boolean entering) {
		if (mc == null) return;
		for (int i = 0; i < 3; i++) {
			mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_TOAST_OUT, 0.8f, 0.5f));
		}
	}

	private static void snapshotEnterTarget(Minecraft mc) {
		if (mc == null || mc.player == null) {
			enterEye = destFeet != null ? destFeet.add(0, 1.6, 0) : null;
			enterYaw = anchorYaw;
			enterPitch = 0f;
			return;
		}
		var p = mc.player;
		enterEye = p.getEyePosition();
		enterYaw = p.getYRot();
		enterPitch = p.getXRot();
	}

	/** 接管期间把"AFK限帧"临时放宽到只在最小化时限帧,归还时还原。
	 *  原版默认 AFK:窗口一失焦就把帧率压到 60——本地飞行常是"挂机看飞行",
	 *  实测日志里 `聚焦=false` 之后帧数恒为 60/s,用户感知就是"帧数被限制住了"。 */
	private static net.minecraft.client.InactivityFpsLimit savedInactivityLimit;
	private static boolean inactivitySaved;

	private static void saveLens(Minecraft mc) {
		if (lensOn || mc == null || mc.options == null) return;
		savedCameraType = mc.options.getCameraType();
		CineHud.save(mc);
		savedSmartCull = mc.smartCull;
		try {
			savedInactivityLimit = mc.options.inactivityFpsLimit().get();
			mc.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
			inactivitySaved = true;
		} catch (RuntimeException ignored) {
		}
		lensOn = true;
	}

	private static void restoreLens(Minecraft mc) {
		if (!lensOn) return;
		lensOn = false;
		CineHud.restore(mc);
		CineHud.clear();
		if (mc == null || mc.options == null) return;
		if (inactivitySaved) {
			inactivitySaved = false;
			try {
				if (savedInactivityLimit != null) {
					mc.options.inactivityFpsLimit().set(savedInactivityLimit);
				}
			} catch (RuntimeException ignored) {
			}
		}
		if (savedCameraType != null) mc.options.setCameraType(savedCameraType);
		if (mc.smartCull != savedSmartCull) {
			mc.smartCull = savedSmartCull;
			if (mc.levelRenderer != null) mc.levelRenderer.needsUpdate();
		}
		savedCameraType = null;
	}

	private static void markSection(Vec3 feet) {
		if (feet == null) {
			lastSectionX = Integer.MIN_VALUE;
			lastSectionZ = Integer.MIN_VALUE;
			return;
		}
		lastSectionX = (int) Math.floor(feet.x / 16.0);
		lastSectionZ = (int) Math.floor(feet.z / 16.0);
	}
}
