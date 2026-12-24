package cn.oleda.find.config;

import cn.oleda.find.FindConfig;

/**
 * 设置界面「合并控件」的纯映射(无 MC 依赖,单测见 SettingModesTest)。
 *
 * <p>到达执行方式(二选一):底层路由仍由 {@code fastArrivalLocalRun} 决定
 * (FastArrivalClient 本地优先);{@code fastArrivalEnabled} 是「服务主开关」——
 * 自动同意传送(FastArrivalClient)、bot 进度 HUD(FastArrivalHud)等单键消费者
 * 依赖它,两种档位都保持 true,不跟着档位翻:本地档 = 现状本地用户的实际状态
 * (both on),行为与旧界面逐键设置完全一致。
 *
 * <p>飞行画面模式(四档):合并 localFullscreenProgress / localTransitionCamera /
 * localGtaCamera,并同步 waypointFlightFullscreen —— 选运镜档时置 false,消除
 * 「点位传送被强制全屏覆盖运镜」的冲突(LocalFlightManager.waypointFullscreenForced
 * 仍按旧键读取,不做任何改动)。
 *
 * <p>点位选择界面版本(二选一):phigrosSelectorUi,新界面(默认)/ 旧界面。旧界面只是微调之前那一版的
 * 样子,操作和流程不变;档位只有旧界面那一档算旧,其它值一律算新界面。
 */
public final class SettingModes {

	/** 到达执行方式档位。 */
	public static final int ARRIVAL_BOT = 0;
	public static final int ARRIVAL_LOCAL = 1;
	public static final int ARRIVAL_AUTO = 2;
	/** 2026-12-20:本地飞行 + 鞘翅烟花推进(不看有没有合格三叉戟)。 */
	public static final int ARRIVAL_FIREWORK = 3;

	/** 选择飞行模式(2026-12-23):自动(三叉戟优先,否则烟花)/ 三叉戟 / 烟花。 */
	public static final int FLIGHT_AUTO = 0;
	public static final int FLIGHT_TRIDENT = 1;
	public static final int FLIGHT_FIREWORK = 2;

	/** 飞行画面模式档位。 */
	public static final int VISUAL_FULLSCREEN = 0;
	public static final int VISUAL_COMPACT = 1;
	public static final int VISUAL_CINE = 2;
	public static final int VISUAL_CINE_GTA = 3;

	/** 点位选择界面版本档位(2026-12-13):新界面(默认)/ 旧界面(开始单版本微调之前那一版的样子)/ 2D 界面(平面整页)。 */
	public static final int SELECTOR_UI_NEW = 0;
	public static final int SELECTOR_UI_LEGACY = 1;
	public static final int SELECTOR_UI_2D = 2;

	private SettingModes() {
	}

	/** 由底层键现值推导「到达执行方式」档位(与 FastArrivalClient 本地优先分流口径一致)。 */
	public static int arrivalMode(FindConfig c) {
		if (c.fastArrivalAutoSelect) return ARRIVAL_AUTO;
		if (!c.fastArrivalLocalRun) return ARRIVAL_BOT;
		return flightMode(c) == FLIGHT_FIREWORK ? ARRIVAL_FIREWORK : ARRIVAL_LOCAL;
	}

	/** 写入「到达执行方式」档位(enabled 恒 true,理由见类注释)。非烟花档保留已选的自动/三叉戟；从烟花切走时回到自动。 */
	public static void applyArrivalMode(FindConfig c, int mode) {
		c.fastArrivalEnabled = true;
		c.fastArrivalAutoSelect = mode == ARRIVAL_AUTO;
		c.fastArrivalLocalRun = mode == ARRIVAL_LOCAL || mode == ARRIVAL_FIREWORK;
		if (mode == ARRIVAL_FIREWORK) {
			c.localFlightMode = FLIGHT_FIREWORK;
		} else {
			int current = flightMode(c);
			c.localFlightMode = current == FLIGHT_FIREWORK ? FLIGHT_AUTO : current;
		}
	}

	/** 读「选择飞行模式」档位:自动/三叉戟/烟花,其它值一律算自动。 */
	public static int flightMode(FindConfig c) {
		return normalizeFlightMode(c.localFlightMode);
	}

	/** 写「选择飞行模式」档位。 */
	public static void applyFlightMode(FindConfig c, int mode) {
		c.localFlightMode = normalizeFlightMode(mode);
	}

	/** 「选择飞行模式」的中文档位名(命令回显/补全共用)。 */
	public static String flightModeLabel(int mode) {
		return switch (normalizeFlightMode(mode)) {
			case FLIGHT_TRIDENT -> "三叉戟";
			case FLIGHT_FIREWORK -> "烟花";
			default -> "自动";
		};
	}

	/** 非法/旧值归一到自动;三叉戟与烟花原样保留。 */
	public static int normalizeFlightMode(int mode) {
		return mode == FLIGHT_TRIDENT || mode == FLIGHT_FIREWORK ? mode : FLIGHT_AUTO;
	}

	/** 由底层键现值推导「飞行画面模式」档位(运镜优先,与 LocalFlightManager.cineOn 口径一致)。 */
	public static int flightVisualMode(FindConfig c) {
		if (c.localTransitionCamera) {
			return c.localGtaCamera ? VISUAL_CINE_GTA : VISUAL_CINE;
		}
		return c.localFullscreenProgress ? VISUAL_FULLSCREEN : VISUAL_COMPACT;
	}

	/** 写入「飞行画面模式」档位(含 waypointFlightFullscreen 同步,见类注释)。 */
	public static void applyFlightVisualMode(FindConfig c, int mode) {
		switch (mode) {
			case VISUAL_COMPACT -> {
				c.localFullscreenProgress = false;
				c.localTransitionCamera = false;
				c.localGtaCamera = false;
				c.waypointFlightFullscreen = false;
			}
			case VISUAL_CINE -> {
				c.localFullscreenProgress = true;
				c.localTransitionCamera = true;
				c.localGtaCamera = false;
				c.waypointFlightFullscreen = false;
			}
			case VISUAL_CINE_GTA -> {
				c.localFullscreenProgress = true;
				c.localTransitionCamera = true;
				c.localGtaCamera = true;
				c.waypointFlightFullscreen = false;
			}
			default -> {
				c.localFullscreenProgress = true;
				c.localTransitionCamera = false;
				c.localGtaCamera = false;
				c.waypointFlightFullscreen = true;
			}
		}
	}

	/** 读「点位选择界面」档位:认识的档位(新界面/ 旧界面/ 2D 界面)原样返回,其它值(含以后新加的档位)一律算新界面。 */
	public static int selectorUi(FindConfig c) {
		return normalizeSelectorUi(c.phigrosSelectorUi);
	}

	/** 写「点位选择界面」档位。 */
	public static void applySelectorUi(FindConfig c, int ui) {
		c.phigrosSelectorUi = normalizeSelectorUi(ui);
	}

	private static int normalizeSelectorUi(int ui) {
		return ui == SELECTOR_UI_LEGACY || ui == SELECTOR_UI_2D ? ui : SELECTOR_UI_NEW;
	}
}
