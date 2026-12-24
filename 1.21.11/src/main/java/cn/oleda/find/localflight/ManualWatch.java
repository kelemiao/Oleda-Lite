package cn.oleda.find.localflight;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * 手飞记录(1.3.16,主人指令「我自己飞还是程序飞都记录」):玩家自己滑翔(不经过本地飞行
 * 程序)也全程留档——会话起止、4Hz 速度采样、2s 摘要、峰值;按键变化经 {@link #pollKeys}
 * 与自动飞共用同一套 key 记录(收发包由 mixin P/C 记录,同一条时间轴)。
 *
 * <p>闸门:连续滑翔 ≥2s 且无 mod 会话/程序在跑才开录(mod 飞行尾段不误触);落地(连续
 * 未滑翔 ≥2s)、程序接管、玩家消失或 30min 兜底时收尾。异常一律吞掉,绝不干扰游戏。
 */
public final class ManualWatch {
	private static boolean active;
	private static long glideSinceMs;
	private static long offGlideSinceMs;
	private static long startAt;
	private static double startX, startY, startZ, peak, lastCovered;
	private static long lastSpdAt, lastSampleAt;
	private static final List<String> samples = new ArrayList<>();
	private static final Map<String, Boolean> keyState = new HashMap<>();

	private ManualWatch() {
	}

	public static void tick(Minecraft mc) {
		try {
			pollKeys(mc);
			LocalPlayer p = mc == null ? null : mc.player;
			if (p == null) {
				if (active) finish("玩家不存在");
				return;
			}
			long now = System.currentTimeMillis();
			if (active && LocalFlightManager.isRunning()) {
				finish("程序接管");
				return;
			}
			boolean flying = p.isFallFlying();
			if (!active) {
				if (flying && !FlightTelemetry.sessionActive() && !LocalFlightManager.isRunning()) {
					if (glideSinceMs == 0) {
						glideSinceMs = now;
					} else if (now - glideSinceMs >= 2000) {
						start(p, now);
					}
				} else {
					glideSinceMs = 0;
				}
				return;
			}
			double hv = Math.hypot(p.getDeltaMovement().x, p.getDeltaMovement().z) * 20.0;
			if (hv > peak) peak = hv;
			lastCovered = Math.hypot(p.getX() - startX, p.getZ() - startZ);
			if (now - lastSpdAt >= 250) {
				lastSpdAt = now;
				FlightTelemetry.spd(hv, p.getY(), lastCovered, p.isUsingItem(), false, p.getX(), p.getZ());
			}
			if (now - lastSampleAt >= 2000) {
				lastSampleAt = now;
				samples.add(Math.round(hv) + "T");
			}
			if (flying) {
				offGlideSinceMs = 0;
			} else {
				if (offGlideSinceMs == 0) offGlideSinceMs = now;
				else if (now - offGlideSinceMs >= 2000) finish("落地");
			}
			if (now - startAt > 30L * 60 * 1000) {
				finish("超时兜底");
			}
		} catch (Throwable ignored) {
		}
	}

	private static void start(LocalPlayer p, long now) {
		active = true;
		startAt = now;
		offGlideSinceMs = 0;
		lastSpdAt = 0;
		lastSampleAt = now;
		startX = p.getX();
		startY = p.getY();
		startZ = p.getZ();
		peak = 0;
		lastCovered = 0;
		samples.clear();
		FlightTelemetry.flightStart(true, "手飞", "手动滑翔", (int) Math.round(p.getY()), "manual-session");
	}

	private static void finish(String reason) {
		active = false;
		glideSinceMs = 0;
		offGlideSinceMs = 0;
		long ms = Math.max(0, System.currentTimeMillis() - startAt);
		FlightTelemetry.flightEnd("手飞结束(" + reason + ")", ms, lastCovered, peak,
				new long[FlightController.Phase.values().length], samples);
	}

	// ── 按键轮询(1.3.16):程序/本人变化都记;use 键按 autoKeyUse 标记区分 src ──

	private static void pollKeys(Minecraft mc) {
		if (mc == null || mc.options == null) {
			return;
		}
		poll("forward", mc.options.keyUp);
		poll("back", mc.options.keyDown);
		poll("left", mc.options.keyLeft);
		poll("right", mc.options.keyRight);
		poll("jump", mc.options.keyJump);
		poll("sneak", mc.options.keyShift);
		poll("sprint", mc.options.keySprint);
		poll("use", mc.options.keyUse);
		poll("attack", mc.options.keyAttack);
	}

	private static void poll(String name, KeyMapping km) {
		if (km == null) {
			return;
		}
		boolean down = km.isDown();
		Boolean prev = keyState.get(name);
		if (prev != null && prev == down) {
			return;
		}
		keyState.put(name, down);
		if (prev == null) {
			return; // 首次填充不算变化
		}
		String src = "use".equals(name)
				&& FlightTelemetry.recentAutoKeyUse(down, System.currentTimeMillis()) ? "auto" : "user";
		FlightTelemetry.key(name, down, src);
	}
}
