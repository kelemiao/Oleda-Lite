package cn.oleda.find.localflight;

/**
 * 飞行 ETA 的统一模型（2026-12-05 主人：「每次飞会一次性提示几十分钟，过一会才会趋于较准确，
 * 不直观也不好用」）。
 *
 * <h2>旧算法为什么离谱</h2>
 * 旧版飞行中的 ETA = 剩余距离 ÷ <b>当前瞬时速度</b>。可起飞前（走到起飞点 / 对准 / 爬升）
 * 水平速度只有 0~4 m/s：15244 格 ÷ 4.3 m/s ≈ 59 分钟 —— 一上来就是「几十分钟」；等巡航加速到
 * 200 m/s，又要靠每 tick 2% 的限幅慢慢滑下来，好几秒后才「趋于较准确」。
 *
 * <h2>现在怎么算</h2>
 * 一趟 = 起飞前 + 爬升 + 巡航（剩余水平距离 ÷ 巡航速度）+ 逼近 + 降落 + 落地步行。
 * 各段耗时与巡航速度取<b>本机历史航班</b>在<b>同一档调参</b>下的实测值
 * （{@link FlightEtaHistory}），没有历史时用 {@link #fallback}。于是下单那一刻的估时就已接近
 * 真值，之后只随剩余距离线性递减；巡航段再拿本趟的实测均速逐步接替历史值（换了一档调参、
 * 或这一趟飞得慢，几秒内自动跟上）。
 *
 * <p>本类是纯计算，不碰 Minecraft / 文件；飞行 HUD、点位选择器、命令标注共用这一份。
 */
public final class FlightEtaModel {

	/** 步行速度（格/秒）—— 与步行段 / 选择器「30 格内直接走」同一个口径。 */
	public static final double WALK_MPS = 4.3;
	/**
	 * 兜底固定段耗时（秒）：取服务器档实测的量级
	 * （起飞前 ≈3.5 / 爬升 ≈7.6 / 逼近 ≈0.4 / 降落 ≈2.6 / 落地步行 ≈1.5）。
	 */
	public static final double FALLBACK_PRE_FLIGHT_S = 3.5, FALLBACK_ASCEND_S = 7.6,
			FALLBACK_APPROACH_S = 0.4, FALLBACK_DESCEND_S = 2.6, FALLBACK_WALK_S = 1.5;
	/** 巡航结束后（逼近 + 降落）通常还会顺带推进的水平距离（格）。 */
	public static final double FALLBACK_CRUISE_END_M = 40.0;
	/** 每记一趟，旧样本的权重（历史要跟着服务器状态 / 微调走，但不被单趟带偏）。 */
	private static final double DECAY = 0.6, KEEP = 0.7;
	/** 单趟巡航里程计入权重的上限（格）：一趟超远飞行不该独占整档的均速。 */
	private static final double MAX_SAMPLE_WEIGHT = 60_000.0;
	/** HUD 估时每 tick 跟随原始值的比例（见 {@link #smooth}）。 */
	public static final double ETA_SMOOTH = 0.35;

	private FlightEtaModel() {
	}

	/**
	 * 一档「调参 + 飞行模式」的系数。耗时字段为 -1 表示这一档还没有这一段的样本
	 * （取值时由 {@link #resolve} 用兜底补齐）。
	 *
	 * @param cruiseMps 巡航均速（m/s）
	 * @param cruiseWeight 这条均速背后累计的巡航里程（格）—— 新样本按里程加权
	 */
	public record Coefficients(double cruiseMps, double cruiseWeight, double preFlightS, double ascendS,
			double approachS, double descendS, double walkS, double cruiseEndM, int flights) {
		public boolean measured() {
			return flights > 0;
		}
	}

	/** 飞行中某一刻所处的段。 */
	public enum Stage { PRE_FLIGHT, ASCEND, CRUISE, APPROACH, DESCEND, WALK }

	/** 兜底系数：固定段取实测量级；巡航速度优先用调参表里的补速目标（格/拍 × 20），其次 50 m/s。 */
	public static Coefficients fallback(FlightParams par, boolean riptide) {
		double cruise = par != null && par.cruiseAssistTarget > 0
				? Math.max(30.0, par.cruiseAssistTarget * 20.0) : 50.0;
		return sanitize(new Coefficients(cruise, 0, FALLBACK_PRE_FLIGHT_S, FALLBACK_ASCEND_S,
				FALLBACK_APPROACH_S, FALLBACK_DESCEND_S, FALLBACK_WALK_S, FALLBACK_CRUISE_END_M, 0));
	}

	/** 同一组系数，换一个巡航速度（bot 代飞时速度与本地档无关，沿用调用方给的值）。 */
	public static Coefficients withCruise(Coefficients c, double cruiseMps) {
		return new Coefficients(clamp(cruiseMps, 5, 600), c.cruiseWeight(), c.preFlightS(), c.ascendS(),
				c.approachS(), c.descendS(), c.walkS(), c.cruiseEndM(), c.flights());
	}

	/** 没有样本的字段（-1）用兜底补齐；数值夹到合理区间。 */
	public static Coefficients resolve(Coefficients measured, Coefficients base) {
		Coefficients f = base == null ? fallback(null, true) : base;
		if (measured == null) return f;
		return sanitize(new Coefficients(measured.cruiseMps() > 0 ? measured.cruiseMps() : f.cruiseMps(),
				measured.cruiseWeight(), pick(measured.preFlightS(), f.preFlightS()),
				pick(measured.ascendS(), f.ascendS()), pick(measured.approachS(), f.approachS()),
				pick(measured.descendS(), f.descendS()), pick(measured.walkS(), f.walkS()),
				pick(measured.cruiseEndM(), f.cruiseEndM()), measured.flights()));
	}

	/** 下单那一刻的整趟估时（秒）。 */
	public static double tripSeconds(double horizontalM, Coefficients c) {
		double remaining = Math.max(0, horizontalM);
		return c.preFlightS() + c.ascendS()
				+ cruiseSeconds(remaining, c.cruiseMps(), c.cruiseEndM())
				+ c.approachS() + c.descendS() + c.walkS();
	}

	/** 巡航段时间：剩余距离里扣掉巡航结束后还会顺带推进的那一小段，再除以巡航速度。 */
	public static double cruiseSeconds(double remainingM, double cruiseMps, double reserveM) {
		double remaining = Math.max(0, remainingM);
		double reserve = Math.max(0, Math.min(reserveM, remaining * 0.5));
		return (remaining - reserve) / clamp(cruiseMps, 5, 600);
	}

	/**
	 * 飞行中某一刻的模型估时（秒）；{@code -1} = 这一段不适用模型（调用方走备用口径）。
	 *
	 * @param stageElapsedS 当前段已经进行的时间
	 * @param orderElapsedS 下单至今的时间（起飞前那段的剩余量 = 历史总长 − 已过时间）
	 * @param preFlightFloorS 起飞前剩余时间的下限（例如还得走到起飞点的步行时间），不适用给 0
	 * @param remainingM 到目标的水平剩余距离
	 * @param walkAfterLandingM 落点已定时「落点 → 目标」的步行距离；未定给 -1
	 * @param cruiseCoveredM 本趟巡航段已推进的水平距离（巡航段用本趟均速接替历史值）
	 * @param cruiseElapsedS 本趟巡航段已进行的时间
	 */
	public static double inflightSeconds(Coefficients c, Stage stage, double stageElapsedS,
			double orderElapsedS, double preFlightFloorS, double remainingM, double walkAfterLandingM,
			double cruiseCoveredM, double cruiseElapsedS) {
		if (c == null || stage == null) return -1;
		double remaining = Math.max(0, remainingM);
		double walk = walkAfterLandingM >= 0
				? Math.max(c.walkS(), walkAfterLandingM / WALK_MPS) : c.walkS();
		double landing = c.approachS() + c.descendS() + walk;
		switch (stage) {
			case WALK -> {
				return remaining / WALK_MPS;
			}
			case PRE_FLIGHT -> {
				double left = Math.max(Math.max(0.5, c.preFlightS() - orderElapsedS), preFlightFloorS);
				return left + c.ascendS()
						+ cruiseSeconds(remaining, c.cruiseMps(), c.cruiseEndM()) + landing;
			}
			case ASCEND -> {
				return Math.max(0.3, c.ascendS() - stageElapsedS)
						+ cruiseSeconds(remaining, c.cruiseMps(), c.cruiseEndM()) + landing;
			}
			case CRUISE -> {
				double historic = cruiseSeconds(remaining, c.cruiseMps(), c.cruiseEndM());
				double live = liveCruiseMps(cruiseCoveredM, cruiseElapsedS);
				if (live <= 0) return historic + landing;
				// 本趟均速的接替权重：进巡航 1s 后开始接替，4s 内从 0 升到 1。
				double w = clamp((cruiseElapsedS - 1) / 4.0, 0, 1);
				return historic * (1 - w) + cruiseSeconds(remaining, live, c.cruiseEndM()) * w + landing;
			}
			case APPROACH -> {
				return Math.max(0.2, c.approachS() - stageElapsedS) + c.descendS() + walk;
			}
			case DESCEND -> {
				return Math.max(0.4, c.descendS() - stageElapsedS) + walk;
			}
			default -> {
				return -1;
			}
		}
	}

	/** 本趟巡航均速（m/s）：进巡航以来的水平推进 ÷ 时间；样本不足返回 -1。 */
	public static double liveCruiseMps(double cruiseCoveredM, double cruiseElapsedS) {
		if (!(cruiseCoveredM > 30) || !(cruiseElapsedS > 1)) return -1;
		return clamp(cruiseCoveredM / cruiseElapsedS, 5, 600);
	}

	/**
	 * 飞行 HUD 的逐 tick 平滑（{@code shown} = 上一 tick 显示的秒数，{@code raw} = 这一刻的原始估时）。
	 * 模型值本身已经是连续量（剩余距离线性递减），这里只抹掉相位切换处的小台阶：
	 * {@value #ETA_SMOOTH} ≈ 3 tick 时间常数。旧版的 0.02 + 每 tick 2% 限幅会把一个离谱的初值
	 * 花好几秒才滑回真值（主人 2026-12-05：「每次飞会一次性提示几十分钟，过一会才会趋于较准确」）。
	 *
	 * @param limitStep 原始值跟着速度抖的段（步行 / 没有模型的应急滑翔）：沿用旧的小幅限变 ——
	 *                  每 tick 最多变 2%（至少 0.25s），数字不乱跳（用户口径 2026-09-26）
	 */
	public static double smooth(double shown, double raw, boolean limitStep) {
		if (!(raw > 0)) return -1;
		if (!(shown > 0)) return raw;
		double delta = (raw - shown) * ETA_SMOOTH;
		if (limitStep) {
			double cap = Math.max(0.25, shown * 0.02);
			delta = Math.max(-cap, Math.min(cap, delta));
		}
		return shown + delta;
	}

	/**
	 * 把一趟到达航班的实测样本并进系数：均速按巡航里程加权（旧权重每趟 ×{@value #DECAY}），
	 * 各段耗时指数平均（旧值 ×{@value #KEEP}）。样本里没有的段（-1）原样保留。
	 */
	public static Coefficients merge(Coefficients old, FlightEtaHistory.Sample s) {
		Coefficients c = old == null ? sanitize(new Coefficients(0, 0, -1, -1, -1, -1, -1, -1, 0)) : old;
		double sampleMps = s.cruiseMps();
		double sampleWeight = sampleMps > 0 ? Math.min(MAX_SAMPLE_WEIGHT, s.cruiseM()) : 0;
		double keptWeight = c.cruiseWeight() * DECAY;
		double weight = keptWeight + sampleWeight;
		double mps = weight > 0
				? (c.cruiseMps() * keptWeight + sampleMps * sampleWeight) / weight : c.cruiseMps();
		return sanitize(new Coefficients(mps, weight, ewma(c.preFlightS(), s.preFlightS()),
				ewma(c.ascendS(), s.ascendS()), ewma(c.approachS(), s.approachS()),
				ewma(c.descendS(), s.descendS()), ewma(c.walkS(), s.walkS()),
				ewma(c.cruiseEndM(), s.cruiseEndM()), c.flights() + 1));
	}

	/** 系数整体缩一笔（拿别处的历史当先验时用）：耗时不变，可信度按比例打折（趟数同样折算）。 */
	public static Coefficients scale(Coefficients c, double weightFactor) {
		return new Coefficients(c.cruiseMps(), c.cruiseWeight() * weightFactor, c.preFlightS(),
				c.ascendS(), c.approachS(), c.descendS(), c.walkS(), c.cruiseEndM(),
				(int) Math.round(c.flights() * weightFactor));
	}

	private static double ewma(double old, double next) {
		if (!(next >= 0)) return old;          // 这趟没经过这一段
		return old < 0 ? next : old * KEEP + next * (1 - KEEP);
	}

	private static double pick(double measured, double fallback) {
		return measured >= 0 ? measured : fallback;
	}

	public static Coefficients sanitize(Coefficients c) {
		return new Coefficients(clamp(c.cruiseMps(), 0, 600), clamp(c.cruiseWeight(), 0, 1.0e7),
				unknownOr(c.preFlightS(), 0.3, 180), unknownOr(c.ascendS(), 0.5, 180),
				unknownOr(c.approachS(), 0, 120), unknownOr(c.descendS(), 0.2, 180),
				unknownOr(c.walkS(), 0, 600), unknownOr(c.cruiseEndM(), 0, 600),
				Math.max(0, c.flights()));
	}

	private static double unknownOr(double v, double min, double max) {
		return v < 0 ? -1 : clamp(v, min, max);
	}

	private static double clamp(double v, double min, double max) {
		return v < min ? min : Math.min(max, v);
	}
}
