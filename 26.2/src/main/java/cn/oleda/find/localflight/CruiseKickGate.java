package cn.oleda.find.localflight;

/**
 * 巡航出脚门（r8，2026-12-12）：松手前判「这一脚结算后服务端速度会不会冲过清零线」。
 *
 * <p>依据（r6/r7 六趟遥测 114 次清零 + 1.21.11 核心判据）：
 * <ul>
 *   <li>清零 = 服务端超时拍把 ≥2 个位置包并进一个窗口：判据 4v² − v服务端² &gt; 160000 (m/s)²，
 *       服务端不领先时 v &gt; 230.9 必清；落点 220 以下的 1104 次送达零清零，
 *       231–260 的几百毫秒内被清 20–60%；</li>
 *   <li>出脚推力恒为 60 m/s，所以「落点不超线」等价于「松手时服务端速度已衰减到 170 上下」；</li>
 *   <li>服务端速度包不是每脚都发：没发的脚在服务端攒着，客户端拿到的只是旧速度。
 *       攒着的冲量跟着客户端一起衰减，按比例估：估计 = 客户端速度 + Σ 60 × 客户端速度/出脚时速度。</li>
 * </ul>
 *
 * <p>只决定放不放行：不写速度、不发任何包。计时全走传入的 now(ms)，便于单测。
 */
final class CruiseKickGate {

	/**
	 * 交出速度上限（三维 m/s，实际服务端交给客户端的值）。r12（2026-12-14）：280，配服务端把线抬到 306 以上用。
	 *
	 * <p>前提：服务端已放宽鞘翅检查（gamerule minecraft:elytra_movement_check false 或
	 * spigot.yml 的 moved-too-quickly-multiplier 15）。没放宽时 280 的锯齿每趟会被拉回十几次，别单独装。
	 * 放宽后锯齿在 226–280、整段都在旧线 231 之上，均值预计约 236–250。纯激流，不写速度。
	 * 可用 -Doleda.handoverCap 做单变量对照（不用重新打包）。
	 */
	static final double LANDING_MAX_MPS = capMps();

	/** 上限的运行时值：默认 280，夹在 220–340。 */
	static double capMps() {
		double v = 280.0;
		try {
			v = Double.parseDouble(System.getProperty("oleda.handoverCap", "280"));
		} catch (RuntimeException ignored) {
			// 非法值用默认
		}
		return Math.max(220.0, Math.min(340.0, v));
	}
	/** 一脚激流的服务端推力（本服实测恒为 3 格/拍）。 */
	static final double KICK_MPS = 60.0;
	/** 释放到服务端结算激流的延迟。 */
	static final long APPLY_MS = 50L;
	/** 速度包到达时比出脚晚这么少 → 这一脚还没来得及结算，该包不可能带着它。 */
	static final long INCLUDED_MS = 40L;
	/** 蓄力期满后门没开最多再蓄这么久，超过照常松手（估计失真时不卡死）。 */
	static final long MAX_EXTRA_HOLD_MS = 2_500L;
	static final long TICK_MS = 50L;
	/** 没有参照速度可用时（刚送达、刚清零）的每拍衰减：六趟实测中位 0.993。 */
	/** 松手到客户端收到速度包之间的拍数（出脚结算 1 拍 + 回包约 85 ms）。 */
	static final double LATENCY_TICKS = 2.0;
	static final double DECAY_PER_TICK = 0.993;
	private static final double MIN_REF_MPS = 20.0;
	private static final double RATIO_MIN = 0.985;
	private static final double RATIO_MAX = 1.003;
	private static final int MAX_PENDING = 4;
	private static final int HISTORY = 8;

	/** 比例式分量：贡献 = 客户端速度 × weight（冲量跟着客户端一起衰减）。 */
	private final double[] weight = new double[MAX_PENDING];
	/** 定值式分量：贡献 = fixed × DECAY^n（出脚时速度太低没法按比例算，或送达时重新定基）。 */
	private final double[] fixed = new double[MAX_PENDING];
	private final long[] fixedSince = new long[MAX_PENDING];
	private final long[] pendAt = new long[MAX_PENDING];
	private int pending;
	private final double[] hvHist = new double[HISTORY];
	private int hvCount;
	private long blockedTicks;
	private double lastEstimate = Double.NaN;
	private double lastLanding = Double.NaN;
	/** 闭环偏差（m/s）：实测交出值 − 出脚时的落点预测，每次交出学一次，一直加到预测上。 */
	private volatile double bias;
	private volatile double predictedAtRelease = Double.NaN;
	private long releasedAt;
	private boolean residualTaken;

	/** 闭环学到的偏差（单测用）。 */
	double bias() {
		return bias;
	}

	/**
	 * 用一次实测交出校准预测：残差 = 实测值 − 出脚时的落点预测，半权平滑，夹 ±15。
	 * 只在「出脚后 40–1500 ms 内、且包值比客户端速度高 20 以上」的包上取一次（其余是旧包/普通纠正）。
	 */
	private void learnResidual(long nowMs, double spdMps) {
		if (residualTaken || !Double.isFinite(predictedAtRelease)) return;
		long age = nowMs - releasedAt;
		if (age < INCLUDED_MS || age > 1_500L) return;
		if (spdMps <= lastHv() + 20.0) return;
		double residual = Math.max(-15.0, Math.min(15.0, spdMps - predictedAtRelease));
		bias = Math.max(-15.0, Math.min(15.0, 0.5 * bias + 0.5 * residual));
		residualTaken = true;
	}

	/** 每个巡航拍喂一次客户端水平速度（衰减参照）。 */
	void noteTick(double hvMps) {
		if (hvMps <= 0) return;
		if (hvCount < HISTORY) {
			hvHist[hvCount++] = hvMps;
		} else {
			System.arraycopy(hvHist, 1, hvHist, 0, HISTORY - 1);
			hvHist[HISTORY - 1] = hvMps;
		}
	}

	/** 服务器速度包到达：客户端拿到的就是包值，只剩「刚出脚、包里还来不及带」的那几脚。 */
	void onServerMotion(long nowMs, double spdMps) {
		learnResidual(nowMs, spdMps);
		double hvRef = lastHv();
		int kept = 0;
		for (int i = 0; i < pending; i++) {
			if (nowMs - pendAt[i] >= INCLUDED_MS) continue;
			if (weight[i] > 0) {
				// 客户端下一拍就要跳到包值，比例式会虚高：改成从此刻按定值衰减
				fixed[i] = hvRef > 0 ? weight[i] * hvRef : KICK_MPS;
				weight[i] = 0;
				fixedSince[i] = nowMs;
			}
			weight[kept] = weight[i];
			fixed[kept] = fixed[i];
			fixedSince[kept] = fixedSince[i];
			pendAt[kept] = pendAt[i];
			kept++;
		}
		pending = kept;
		hvCount = 0;
	}

	/** 真踢已发出 RELEASE_USE_ITEM：这一脚的冲量还没被任何速度包带回。 */
	void onRelease(long nowMs, double hvMps) {
		predictedAtRelease = lastLanding;
		releasedAt = nowMs;
		residualTaken = false;
		if (pending >= MAX_PENDING) return;
		int i = pending++;
		pendAt[i] = nowMs;
		fixedSince[i] = nowMs;
		double ref = hvMps * recentRatio();
		if (ref >= MIN_REF_MPS) {
			weight[i] = KICK_MPS / ref;
			fixed[i] = 0;
		} else {
			weight[i] = 0;
			fixed[i] = KICK_MPS;
		}
	}

	/** 服务器位置校正：速度归零或保留速度，两边都从客户端当前速度重新对齐。 */
	void onServerCorrection() {
		pending = 0;
		hvCount = 0;
	}

	/** 当前服务端水平速度估计（m/s）：客户端速度 + 尚未回包的各脚冲量。 */
	double estimate(long nowMs, double hvNow) {
		double e = hvNow;
		for (int i = 0; i < pending; i++) {
			if (weight[i] > 0) e += hvNow * weight[i];
			else e += fixed[i] * decay(nowMs - fixedSince[i]);
		}
		return e;
	}

	/**
	 * 能否松手。{@code hvNow}/{@code vyNow} 是客户端当前水平/竖直速度，{@code pitchDeg} 是服务端
	 * 结算时用的俯仰（正=低头）。这一脚结算后的三维速度不超过 {@link #LANDING_MAX_MPS} 才放行。
	 */
	boolean allowsRelease(long nowMs, double hvNow, double vyNow, float pitchDeg) {
		double k = recentRatio();
		double est = estimate(nowMs, hvNow);
		double landing = landingAfterKick(est, vyNow, pitchDeg, k);
		lastEstimate = est;
		lastLanding = landing;
		boolean ok = pending < MAX_PENDING && landing <= LANDING_MAX_MPS;
		if (!ok) blockedTicks++;
		return ok;
	}

	/**
	 * 能否开始蓄力：预计 {@code leadMs} 后松手时门会开。估计偏晚只会多蓄一会，不会早放
	 * （真正的把关在 {@link #allowsRelease}）。
	 */
	boolean allowsStart(long nowMs, double hvNow, double vyNow, long leadMs) {
		if (pending >= MAX_PENDING) return false;
		double k = recentRatio();
		double ticks = leadMs / (double) TICK_MS;
		double hvPred = hvNow * Math.pow(k, ticks);
		double est = hvPred;
		for (int i = 0; i < pending; i++) {
			if (weight[i] > 0) {
				est += hvPred * weight[i];
			} else {
				est += fixed[i] * decay(nowMs + leadMs - fixedSince[i]);
			}
		}
		lastEstimate = est;
		lastLanding = landingAfterKick(est, vyNow, 0f, k);
		return lastLanding <= LANDING_MAX_MPS;
	}

	/** 松手 LATENCY_TICKS 后客户端收到速度包时的三维速度（落点），加上闭环学到的偏差。 */
	private double landingAfterKick(double estHv, double vyNow, float pitchDeg, double k) {
		double rad = Math.toRadians(pitchDeg);
		double hv = estHv * Math.pow(k, 1.0 + LATENCY_TICKS) + KICK_MPS * Math.cos(rad) * Math.pow(k, LATENCY_TICKS);
		double vy = vyNow - KICK_MPS * Math.sin(rad);
		return Math.hypot(hv, vy) + bias;
	}

	/** 最近几拍的客户端速度比值（每拍）。没有参照时取 {@link #DECAY_PER_TICK}。 */
	double recentRatio() {
		if (hvCount < 2) return DECAY_PER_TICK;
		double a = hvHist[0];
		double b = hvHist[hvCount - 1];
		if (a < MIN_REF_MPS || b <= 0) return DECAY_PER_TICK;
		double r = Math.pow(b / a, 1.0 / (hvCount - 1));
		return Math.max(RATIO_MIN, Math.min(RATIO_MAX, r));
	}

	private double lastHv() {
		return hvCount > 0 ? hvHist[hvCount - 1] : 0;
	}

	private static double decay(long ageMs) {
		if (ageMs <= 0) return 1.0;
		return Math.pow(DECAY_PER_TICK, ageMs / (double) TICK_MS);
	}

	double lastEstimate() {
		return lastEstimate;
	}

	double lastLanding() {
		return lastLanding;
	}

	/** 自上次取走以来被门挡下的拍数（取走即清零）。 */
	long takeBlockedTicks() {
		long n = blockedTicks;
		blockedTicks = 0;
		return n;
	}

	int pending() {
		return pending;
	}

	/** 客户端上一拍的水平速度(读包线程只读:判一个速度包是不是带着推力来的)。 */
	double lastClientSpeed() {
		return lastHv();
	}
}
