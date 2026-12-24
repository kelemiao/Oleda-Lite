package cn.oleda.find.cinematic;

/**
 * 运镜纯数学(代码级裁剪移植自 MIT 协议项目 hookuru/GrandTeleport 的
 * TeleportTransitionController mc1_21_11 版——只要镜头数学/闪光/缓动,不要它的
 * 命令拦截/服务端/远景兼容/跨维度/自定义音效(商业授权素材,本来就没拿);
 * 原版音效只用原版自带 SoundEvents,由 FlightCameraDirector 直接播)。
 * 纯 double/float 运算,不依赖 MC 类,可单测。
 */
public final class CineMath {

	private CineMath() {
	}

	public static float clamp01(float v) {
		return v < 0f ? 0f : (v > 1f ? 1f : v);
	}

	/**
	 * GrandTeleport 的 travelEaseProgress(横移缓动):两端缓入缓出、中段匀速滑行。
	 * GT 用固定 tick 数(TRAVEL_EASE_EDGE_TICKS)对 20~60 拍的横移段;我们的横移段被拉长到
	 * 整趟飞行,所以这里用**比例**(每端 25%)表达同一条曲线形状。
	 * 核心是 integratedSmoothStep(∫smoothstep)= x³-0.5x⁴,保证速度连续、端点速度为零。
	 */
	public static double travelEaseProgress(float progress) {
		final double total = 1.0;
		final double edge = 0.25;
		double elapsed = (progress < 0f ? 0.0 : (progress > 1f ? 1.0 : progress)) * total;
		double weightedTotal = Math.max(1.0e-9, total - edge);
		if (elapsed < edge) {
			return integratedSmoothStep(elapsed / edge) * edge / weightedTotal;
		}
		double steadyEnd = total - edge;
		if (elapsed <= steadyEnd) {
			return (edge * 0.5 + elapsed - edge) / weightedTotal;
		}
		double decelElapsed = elapsed - steadyEnd;
		double beforeDecel = edge * 0.5 + Math.max(0.0, total - edge * 2.0);
		return (beforeDecel + edge * integratedSmoothStepDown(decelElapsed / edge)) / weightedTotal;
	}

	private static double integratedSmoothStep(double x) {
		double v = x < 0.0 ? 0.0 : (x > 1.0 ? 1.0 : x);
		return v * v * v - 0.5 * v * v * v * v;
	}

	private static double integratedSmoothStepDown(double x) {
		double v = x < 0.0 ? 0.0 : (x > 1.0 ? 1.0 : x);
		return v - integratedSmoothStep(v);
	}

	public static float smoothStep(float value) {
		float x = clamp01(value);
		return x * x * (3f - 2f * x);
	}

	static float cubicBezier(float t, float control1, float control2) {
		float oneMinusT = 1f - t;
		return 3f * oneMinusT * oneMinusT * t * control1
				+ 3f * oneMinusT * t * t * control2
				+ t * t * t;
	}

	static float cubicBezierDerivative(float t, float control1, float control2) {
		float oneMinusT = 1f - t;
		return 3f * oneMinusT * oneMinusT * control1
				+ 6f * oneMinusT * t * (control2 - control1)
				+ 3f * t * t * (1f - control2);
	}

	/** 0..1 缓动(与 GrandTeleport 同曲线:ease-in-out,牛顿迭代 5 次)。 */
	public static float easeInOut(float progress) {
		float x = clamp01(progress);
		float t = x;
		for (int i = 0; i < 5; i++) {
			float currentX = cubicBezier(t, 0.42f, 0.58f);
			float derivative = cubicBezierDerivative(t, 0.42f, 0.58f);
			if (Math.abs(derivative) < 0.0001f) break;
			t = clamp01(t - (currentX - x) / derivative);
		}
		return cubicBezier(t, 0f, 1f);
	}

	/** 单段直达高度(关 GTA 多段时用):0→top 一次平滑到位,无台阶闪现。 */
	public static double directAltitude(float progress, double top) {
		return top * easeInOut(progress);
	}

	// ── 以下与 GrandTeleport mc1_21_11 版逐式对应(重命名为小驼峰,语义不变) ──

	/** 台阶闪光脉冲:stepTick 后 7 tick 内 (1-x)² 衰减,之外为 0。 */
	public static float pulseAfter(float tick, float startTick) {
		float age = tick - startTick;
		if (age < 0f || age > 7f) return 0f;
		float x = age / 7f;
		return (1f - x) * (1f - x);
	}

	public static float easeOutCubic(float progress) {
		float x = clamp01(progress);
		float inverse = 1f - x;
		return 1f - inverse * inverse * inverse;
	}

	/** 身体段视角进度(比高度走得快 1.5 倍,先转头再到位)。 */
	public static float bodyLookProgress(float progress) {
		return easeOutCubic(clamp01(progress * 1.5f));
	}

	public static float lerpFloat(float from, float to, float progress) {
		float x = clamp01(progress);
		return from + (to - from) * x;
	}

	/** yaw 插值(走最短弧,不转大圈)。 */
	public static float lerpDegrees(float from, float to, float progress) {
		return from + wrapDegrees(to - from) * clamp01(progress);
	}

	static float wrapDegrees(float value) {
		float wrapped = value % 360f;
		if (wrapped >= 180f) wrapped -= 360f;
		if (wrapped < -180f) wrapped += 360f;
		return wrapped;
	}

	/** 台阶内滑翔:线性起步 + Hermite ease-out 收尾(镜头不停顿)。 */
	public static double glideBetween(float frameTick, float startTick, float endTick, boolean longEase) {
		float progress = (frameTick - startTick) / Math.max(1f, endTick - startTick);
		return longEase ? longEaseOut(progress) : linearThenEaseOut(progress);
	}

	static double linearThenEaseOut(float value) {
		return hermiteEaseOutFromLinear(clamp01(value), 0.64, 1.08);
	}

	static double longEaseOut(float value) {
		return hermiteEaseOutFromLinear(clamp01(value), 0.36, 1.0);
	}

	static double hermiteEaseOutFromLinear(double x, double decelStart, double linearSpeed) {
		if (x <= decelStart) return x * linearSpeed;
		double t = (x - decelStart) / (1.0 - decelStart);
		double t2 = t * t;
		double t3 = t2 * t;
		double y0 = decelStart * linearSpeed;
		double m0 = linearSpeed * (1.0 - decelStart);
		double h00 = 2.0 * t3 - 3.0 * t2 + 1.0;
		double h10 = t3 - 2.0 * t2 + t;
		double h01 = -2.0 * t3 + 3.0 * t2;
		double y = h00 * y0 + h10 * m0 + h01;
		return Math.max(0.0, Math.min(1.0, y));
	}

	/** 缩放抖动包络输出(与 GrandTeleport 同频同幅:俯仰单向负偏,偏航微摆)。 */
	public static float[] zoomShake(float frameTick, float envelope) {
		double e = Math.max(0.0, Math.min(1.0, envelope));
		double verticalWave = Math.sin(frameTick * 0.105) * 0.74
				+ Math.sin(frameTick * 0.052 + 1.6) * 0.26;
		double horizontalWave = Math.sin(frameTick * 0.105 + 2.1) * 0.78
				+ Math.sin(frameTick * 0.15 + 0.35) * 0.22;
		double pitchShake = (Math.max(-1.0, Math.min(1.0, verticalWave)) - 1.0) * 0.5 * 1.05 * e;
		double yawShake = horizontalWave * 0.15 * e;
		return new float[]{(float) yawShake, (float) pitchShake};
	}
}
