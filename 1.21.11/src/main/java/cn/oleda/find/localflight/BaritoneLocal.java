package cn.oleda.find.localflight;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.process.ICustomGoalProcess;
import net.minecraft.core.BlockPos;

/**
 * Baritone 门面:mod 其余代码只通过这里使用寻路能力。
 * 首次初始化即强制关闭破坏/放置/自动切物品栏(allowBreak/allowPlace/allowInventory=false),
 * 且裁剪后的 Baritone 无 CommandSystem(# 指令不存在),唯一入口是本类的 pathTo/cancel。
 * 所有方法必须在客户端主线程调用。
 */
public final class BaritoneLocal {

	private static boolean configured;
	/** 无限落差窗口的原始值(进入窗口时快照,退出时还原)。 */
	private static boolean fallSaved;
	private static int fallSavedNoWater;
	private static int fallSavedBucket;

	private BaritoneLocal() {
	}

	/** 强制安全配置(幂等,首次调用生效)。 */
	public static synchronized void ensureConfigured() {
		if (configured) return;
		var settings = BaritoneAPI.getSettings();
		settings.allowBreak.value = false;
		settings.allowBreakAnyway.value = java.util.List.of();
		settings.allowPlace.value = false;
		settings.allowInventory.value = false;
		settings.allowSprint.value = true;
		// allowParkour **必须保持 false**(2026-09-24 踩坑):开成 true 后男中音会主动跳矮墙/
		// 贴墙找落脚点,玩家看到的就是「试图穿过石墙」。它改的是**路线**不是**速度**,
		// 不添加移动速度属性修饰符，寻路沿用游戏的正常移动速度。
		// A* 轨迹线渲染(裁剪时链路完整保留;这里确保开关打开)。
		// 目标框**关掉**(用户口径 2026-09-26):那个绿色方框挡视线。
		settings.renderGoal.value = false;
		settings.renderPath.value = true;
		// 寻路线配色:Baritone 默认 currentPath=红、nextPath=品红、best=蓝、recent=青,
		// 在游戏里很跳。统一改白(用户口径 2026-09-26「男中音的寻路线颜色从红色改为白色」)。
		settings.colorCurrentPath.value = java.awt.Color.WHITE;
		settings.colorNextPath.value = java.awt.Color.WHITE;
		settings.colorBestPathSoFar.value = java.awt.Color.WHITE;
		settings.colorMostRecentConsidered.value = java.awt.Color.WHITE;
		configured = true;
	}

	/**
	 * 无限落差窗口(2026-09-21,用户口径「复现 bot 寻路无限落差向下走」):
	 * bot 端 pathfinder 的 maxDropDown=Infinity(A* 可规划任意高度的下落边),
	 * Java Baritone 的对应闸是 maxFallHeightNoWater(默认 3)——不改的话
	 * 「落点 → 目标」的最后一段步行会被几格落差卡死。
	 *
	 * <p><b>只在点位落地的步行段开启、走完立刻还原</b>:无限落差意味着允许从悬崖直接下去,
	 * 平时(走去起飞点等)保持默认值,避免把「绝不丢装备」的安全面打开。开启期间
	 * {@link LocalFlightManager} 还会盯下落中的玩家自动展开鞘翅受控缓降(防摔伤)。
	 */
	public static synchronized void setUnlimitedFall(boolean on) {
		ensureConfigured();
		var settings = BaritoneAPI.getSettings();
		if (on) {
			if (!fallSaved) {
				fallSavedNoWater = settings.maxFallHeightNoWater.value;
				fallSavedBucket = settings.maxFallHeightBucket.value;
				fallSaved = true;
			}
			settings.maxFallHeightNoWater.value = 4096;
			settings.maxFallHeightBucket.value = 4096;
		} else if (fallSaved) {
			settings.maxFallHeightNoWater.value = fallSavedNoWater;
			settings.maxFallHeightBucket.value = fallSavedBucket;
			fallSaved = false;
		}
	}

	/** 向目标方块寻路并执行(只走/跳/游,不挖不放)。返回 false 表示 Baritone 不可用。 */
	public static boolean pathTo(BlockPos pos) {
		ensureConfigured();
		ICustomGoalProcess process = primary().getCustomGoalProcess();
		if (process == null) return false;
		Goal goal = new GoalBlock(pos.getX(), pos.getY(), pos.getZ());
		process.setGoalAndPath(goal);
		return true;
	}

	/** 寻路到目标附近(半径内即可,GoalNear 三维)——落点步行用,精确格站不上去时不苛求。 */
	public static boolean pathToNear(BlockPos pos, int radius) {
		ensureConfigured();
		ICustomGoalProcess process = primary().getCustomGoalProcess();
		if (process == null) return false;
		Goal goal = new GoalNear(pos, Math.max(0, radius));
		process.setGoalAndPath(goal);
		return true;
	}

	/** 取消全部寻路(立即尽力取消)。 */
	public static void cancel() {
		ensureConfigured();
		primary().getPathingBehavior().cancelEverything();
	}

	/** 是否空闲(没有寻路进程在跑)。 */
	public static boolean isIdle() {
		ensureConfigured();
		return !primary().getCustomGoalProcess().isActive();
	}

	/**
	 * 男中音是否正在寻路（含算路中 / 暂停待续）。
	 *
	 * <p>与 {@link #isIdle} 的区别：这个**永不抛**。守卫在每 tick 的路径上调用，
	 * 尚未加入世界、primary 未就绪等瞬态都按「没有在寻路」处理。
	 */
	public static boolean isPathing() {
		try {
			IBaritone baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
			if (baritone == null) return false;
			var pb = baritone.getPathingBehavior();
			if (pb != null && (pb.isPathing() || pb.hasPath() || pb.getInProgress().isPresent())) return true;
			var cg = baritone.getCustomGoalProcess();
			return cg != null && cg.isActive();
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * Whether it is safe to start a path this tick.
	 *
	 * <p>Cross-dimension teleports can leave Baritone's {@code WorldProvider}
	 * pointing at the previous world, or leave the destination chunks missing.
	 * Starting there makes Baritone consume the path request and immediately
	 * return idle. Reading {@code getCurrentWorld()} also lets Baritone's
	 * built-in broken-load detector switch worlds before we dispatch.
	 */
	public static boolean isWorldReadyForPath(net.minecraft.client.Minecraft mc, BlockPos origin) {
		try {
			if (mc == null || mc.level == null || origin == null) return false;
			IBaritone baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
			if (baritone == null || baritone.getWorldProvider().getCurrentWorld() == null) return false;
			int cx = origin.getX() >> 4;
			int cz = origin.getZ() >> 4;
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					if (!mc.level.hasChunk(cx + dx, cz + dz)) return false;
				}
			}
			return true;
		} catch (Throwable ignored) {
			return false;
		}
	}

	/** 目标是否已到达(玩家在目标方块或其正上方一格)。 */
	public static boolean isInGoal(BlockPos pos) {
		ensureConfigured();
		return new GoalBlock(pos.getX(), pos.getY(), pos.getZ()).isInGoal(
				(int) Math.floor(net.minecraft.client.Minecraft.getInstance().player.getX()),
				(int) Math.floor(net.minecraft.client.Minecraft.getInstance().player.getY()),
				(int) Math.floor(net.minecraft.client.Minecraft.getInstance().player.getZ()));
	}

	private static IBaritone primary() {
		IBaritone baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
		if (baritone == null) {
			throw new IllegalStateException("Baritone primary instance unavailable");
		}
		return baritone;
	}
}
