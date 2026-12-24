package cn.oleda.find.localflight;

/**
 * 巡航连踢档（r9，2026-12-13）：把推力攒在服务端，等它一次交出来。
 *
 * <p>依据（r6/r7/r8 的遥测）：
 * <ul>
 *   <li>服务端交出速度的规则：上一脚送达后 1 秒内再出的脚当场给推力，否则攒着不发，等客户端衰减到
 *       它手里速度的约 75%——一脚攒到客户端 173、两脚约 185、三脚约 175 才交；</li>
 *   <li>r8 每次只攒一脚：客户端衰减到 174 才出脚，落点被钉在 231，均值 193–196；
 *       连踢档每 650 ms 出一脚连出 3 脚，服务端一次交出 110–160 m/s，落点 295–340，
 *       没有清零的周期均值算出来 236–250（没飞过）；</li>
 *   <li>落点超过 231 就没有领先量：客户端在 231 以上时，服务端一旦把两个位置包并在一拍就清零。
 *       连踢档四到六成时间在这个区间，清零几次取决于服务端卡不卡。</li>
 * </ul>
 *
 * <p>只决定开始蓄力和松手的时机：不写速度、不发任何包、不改朝向。清零后交给恢复档和 r8 出脚门。
 */
final class CruiseKickBurst {

	/**
	 * r13（2026-12-15）：默认打开连踢档。用户实测后的方向是「不躲拉回、拼均值」：躲拉回只能把顶压在
	 * 231 以下（均值 193–194），连踢档的干净巡航今天实测 215–219，加上快速恢复/入场还能再抬。
	 * 要对照关掉时用 {@code -Doleda.cruiseBurst=false}，不用重新打包。
	 */
	static final boolean ENABLED = "true".equalsIgnoreCase(System.getProperty("oleda.cruiseBurst", "true"));
	/**
	 * 一次连踢攒几脚（r9：3；r16 试过 4 又改回 3）。
	 *
	 * <p>r16 实测（12-16 01:06–01:14 三趟）：4 脚确实能出 350–386 的落点，但服务端经常只交出其中 2–4 脚的量
	 * （安静趟 4 脚均 310，反不如 3 脚的 323），干净锯齿仍是 300 / 3.1 秒——4 脚只增加落点方差，没带来均匀增益。
	 */
	static final int KICKS = 3;
	/**
	 * 攒满后迟迟等不到送达、客户端又衰减到这里以下：补一脚，把比例压下去逼服务端交出。
	 */
	static final double RESCUE_MPS = 140.0;
	static final long IVL_MS = 650L;
	static final long HOLD_MS = 600L;
	/** 最后一脚松手后这么久内不按「spin 沉默」判失效：连踢的送达本来就要等客户端衰减到线。 */
	static final long ANSWER_GRACE_MS = 1_500L;
	/** 速度包比上一个高出这么多 = 服务端把攒着的激流交出来了。 */
	static final double BOOST_GAIN_MPS = 25.0;

	// r27：只移动高速平飞周期的首脚。后续两脚沿用原间隔，按起蓄后的 6 秒净推进比较。
	static final double TRIAL_START_MPS = 300.0;
	static final double TRIAL_HEIGHT_ERROR = 3.0;
	static final double TRIAL_MIN_DISTANCE = 2_500.0;
	static final long TRIAL_WINDOW_MS = 6_000L;
	private long nextTrialAt;
	private boolean lateNext = java.util.concurrent.ThreadLocalRandom.current().nextBoolean();

	enum Trial {
		NONE(HOLD_MS), CONTROL(HOLD_MS), LATE(850L);

		final long holdMs;

		Trial(long holdMs) {
			this.holdMs = holdMs;
		}
	}

	Trial startTrial(long now, int pending, double speed, double heightError, double distance) {
		if (pending != 0 || limit(now) != KICKS || now < nextTrialAt
				|| speed < TRIAL_START_MPS || Math.abs(heightError) > TRIAL_HEIGHT_ERROR
				|| distance <= TRIAL_MIN_DISTANCE) return Trial.NONE;
		// 每趟随机选起始组，随后交替。即使中途清零，也保留这一组的完整观察窗口。
		nextTrialAt = now + TRIAL_WINDOW_MS;
		Trial trial = lateNext ? Trial.LATE : Trial.CONTROL;
		lateNext = !lateNext;
		return trial;
	}

	// 两次相近的恢复触发一次短保护。8 秒包含恢复本身，通常还够两轮两脚连踢。
	// r25 保护期间每次恢复都续期，单趟有 108 秒正常巡航停留在两脚档。
	static final long REPEAT_MS = 18_000L;
	static final long REDUCED_MS = 8_000L;
	private long lastRecoveryAt = -1;
	private long reducedUntil;

	void noteRecovery(long now) {
		if (now < reducedUntil) return;
		if (lastRecoveryAt >= 0 && now - lastRecoveryAt <= REPEAT_MS) {
			reducedUntil = now + REDUCED_MS;
			lastRecoveryAt = -1;
		} else {
			lastRecoveryAt = now;
		}
	}

	int limit(long now) {
		return now < reducedUntil ? 2 : KICKS;
	}

	/** 起蓄和释放都检查同一个上限。低速长时间等不到推力时仍允许补踢。 */
	boolean allowsKick(long now, int pending, double hvNow) {
		return pending < limit(now) || hvNow < RESCUE_MPS;
	}

	/** 松手后在等服务端交出速度的这段时间，不算「服务端停止结算」。 */
	static boolean inAnswerGrace(int pending, long msSinceRelease) {
		return pending > 0 && msSinceRelease >= 0 && msSinceRelease < ANSWER_GRACE_MS;
	}
}
