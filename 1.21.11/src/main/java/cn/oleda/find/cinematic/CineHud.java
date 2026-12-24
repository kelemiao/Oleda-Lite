package cn.oleda.find.cinematic;

import net.minecraft.client.Minecraft;
import cn.oleda.find.compat.HudHide;

/**
 * 运镜 HUD 显隐(按版本适配的薄层):原版在运镜首尾藏 HUD,巡航跟拍段还给玩家看聊天。
 * save/restore 配对由 FlightCameraDirector 驱动;clear 只在最终归还时调。
 */
public final class CineHud {

	private static boolean saved;
	private static final Object OWNER = new Object();


	private CineHud() {
	}

	/** 标记本轮运镜持有 HUD，重复调用不覆盖。 */
	public static void save(Minecraft mc) {
		if (saved || mc == null || mc.options == null) return;
		saved = true;
		HudHide.hold(mc, OWNER, false);
	}

	/** 藏 HUD。 */
	public static void hide(Minecraft mc) {
		if (mc == null || mc.options == null) return;
		HudHide.hold(mc, OWNER, true);
	}

	/** 结束运镜时确保 HUD 可见；只恢复本轮持有的 HUD。 */
	public static void restore(Minecraft mc) {
		if (!saved || mc == null || mc.options == null) return;
		HudHide.hold(mc, OWNER, false);
	}

	/** 清存档(最终归还镜头时调)。 */
	public static void clear() {
		HudHide.release(Minecraft.getInstance(), OWNER);
		saved = false;
	}
}
