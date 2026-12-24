package cn.oleda.find.localflight;

/**
 * 激流「服务端停止结算」自动检测与重触发（保留沉默与释放证据判定）。
 *
 * <p>实测依据(RIPTIDE-SPEED-zh.md §5,2026-09-13):服务端激流会**成串失效** —— 同一趟飞行里
 * 连续 15+ 次 RELEASE 不结算(耐久Δ 恒 +0、速度退化成纯滑翔),再连续几十次恢复;
 * mod 侧请求链路完好(START/RELEASE 成对出现、无 using 残留、非耐久门)。
 * 客户端能看到的「服务端还在不在结算」的诚实信号有两个:
 * <ul>
 *   <li>{@code isAutoSpinAttack()} 旗(本服激流是自定义附魔,客户端零预测,该旗只可能来自
 *       服务端同步;见 FlightController.stopKick)—— 慢通道证据;</li>
 *   <li>主手三叉戟耐久实际减少时作为恢复证据；没有损耗不单独触发快速中断。</li>
 * </ul>
 *
 * <p>慢通道判据(沿用 2026-09-19):巡航踢照发,但 spin 旗持续沉默超过 aliveTimeout(**且**沉默
 * 期里确有 ≥2 发**已确认未结算**的释放:最新一发的结果尚不可知、不计入,所以合计至少 3 发)
 * → 判「服务端已停止激流结算」→ {@link #enterReArm} 暂停踢发送(首次 1 个踢间隔=800ms,
 * 失败才 2 递进封顶;连续 ≥5 次回落首试档保持踢流,1.3.5),到点由踢循环打一发全新蓄力-释放,重新触发激流。
 * 暂停/重试的**接替期**内速度由接替保底兜着(失效时本就没有服务端动量,暂停几乎零代价);
 * spin 旗或耐久Δ 任一确认恢复 → 暂停立即作废、踢节拍复原、保底撤掉。
 * 60s 内没有再触发则尝试档清零(下次从最短暂停重试)。
 *
 * <p>纯逻辑(不碰 Minecraft),计时全走传入的 now(ms),便于单测。检测与恢复都只在本类状态机
 * 里,不发任何包;重触发后的那一发踢走既有 startKick 链路(自带 using 残留清理)。
 */
final class KickReArm {

	/** 这么久没有再触发 → 尝试档清零(下次从最短暂停重新试)。 */
	static final long ATTEMPT_RESET_MS = 60_000;
	/** 暂停递进的间隔倍数封顶(1.3.5:4→2——实机证明长拒绝期与暂停长短无关,长暂停只饿死踢)。 */
	static final int PAUSE_CAP_INTERVALS = 2;
	/** 连续失败这么多次 → 视作「持续拒绝态」:回落到首试暂停,保持踢流抢恢复窗口(1.3.5)。 */
	static final int SUSTAINED_ATTEMPT = 5;

	/** 最近一次「服务端还活着」的时刻(观测到 spin=true 或耐久Δ≥1;重触发后重新计时)。 */
	private long lastAliveAt;
	/** 上次进入重触发的时刻(尝试档计时基准;0=从未)。 */
	private long lastReArmAt;
	/** 本段累计的重触发次数(0=正常),决定暂停长度(首试 1 个踢间隔,之后 2/3/4 递进封顶)。 */
	private int attempt;
	/** 暂停截止时刻(now >= 本值 = 未在暂停)。 */
	private long reArmUntil;
	/** 自上次存活以来完成的真实释放次数(慢通道:沉默期必须确实在踢才判失效)。 */
	private int releasesSinceAlive;
	/** 连续耐久未变化的采样次数（仅作遥测）。 */
	private int consecUnsettled;

	KickReArm(long now) {
		this.lastAliveAt = now;
	}

	/** 观测到 spin=true(或耐久Δ≥1):服务端激流活着。返回 true = 本次观测结束了等待中的暂停
	 *  (即恢复;暂停立即作废,不等原截止时刻 —— 迟到的 spin 说明服务端一直在结算)。 */
	boolean noteAlive(long now) {
		lastAliveAt = now;
		releasesSinceAlive = 0;
		consecUnsettled = 0;
		boolean recovered = attempt > 0;
		if (recovered) {
			reArmUntil = now;
		}
		attempt = 0;
		return recovered;
	}

	/** 记一次已发出的真实释放(RELEASE_USE_ITEM)。 */
	void noteRelease() {
		releasesSinceAlive++;
	}

	/**
	 * 上一发释放的耐久Δ(控制器在下一发起踢时采样,距释放 ≥1 个踢间隔 ≫ RTT,结果必已落地)。
	 * Δ≥1 = 服务端结算了那一发(存活证据,等同于 {@link #noteAlive});Δ=0 = **确认未结算**
	 * （仅记录连续次数，不单独触发中断）。只在主手仍是同一把可损三叉戟时调用(控制器负责把关)。
	 *
	 * @return true = 本次是存活证据。
	 */
	boolean noteSettleDelta(int delta, long now) {
		if (delta > 0) {
			noteAlive(now);
			return true;
		}
		consecUnsettled++;
		return false;
	}

	/**
	 * 慢通道:是否该进入重触发 —— 暂停已结束、spin 沉默超时、且沉默期里已有 minReleases 发
	 * **确认未结算**的释放。
	 *
	 * <p>「确认」口径:最新一发释放的结算结果永远未知(其 spin 最快也要 RTT+1 tick 才可能可见),
	 * 而本判定只在「未蓄力」窗口被求值 —— 窗口里其余释放都比最新一发早至少一个踢间隔,结果早已落地。
	 * 所以减去最新一发(2026-09-19 复验:早先「释放后加计时宽限」的方案在较短循环间隔下
	 * interval−hold=250ms &lt; 宽限,判定窗整体消失 = 功能静默失效;结构性排除最新一发无此问题)。
	 *
	 * <p>口径取舍(2026-09-19 终验仿真):判到「2 发确认未结算」即触发,不等第 3 发确认 ——
	 * 万一服务端恰在未知的那发恢复,会白进一次暂停,但恢复路径 ~100ms 内即作废它
	 * (仿真口径:实际暂停 ≈100ms、丢踢 0、踢节拍最多前移 150ms),换来首哑后 ~2.4s 的快速反应。
	 */
	boolean shouldReArm(long now, long aliveTimeoutMs, int minReleases) {
		return now >= reArmUntil
				&& now - lastAliveAt > aliveTimeoutMs
				&& releasesSinceAlive - 1 >= minReleases;
	}

	/**
	 * 进入暂停。返回暂停截止时刻(ms),调用方据此安排暂停结束后的第一发踢。
	 *
	 * <p>暂停倍数 = firstPauseIntervals + attempt − 1,封顶 {@link #PAUSE_CAP_INTERVALS}
	 * (2026-10-10:首试默认 1 个踢间隔=800ms,比旧版固定 2 个间隔更快;重启速度优先,
	 * 连续失败才 2 递进)。
	 *
	 * <p>1.3.5(夜航实测):服务器「持续拒绝态」可长达一两百秒,与暂停长短无关——长暂停
	 * 只会饿死踢频、拖慢恢复后的追赶。故封顶 4→2,且在 attempt ≥ {@link #SUSTAINED_ATTEMPT}
	 * 后**回落首试档**:保持踢流,抢服务器恢复的第一时间窗。
	 */
	long enterReArm(long now, long kickIntervalMs, int firstPauseIntervals) {
		if (now - lastReArmAt > ATTEMPT_RESET_MS) {
			attempt = 0;
		}
		attempt++;
		lastReArmAt = now;
		int first = Math.max(1, Math.min(firstPauseIntervals, PAUSE_CAP_INTERVALS));
		int mult = attempt >= SUSTAINED_ATTEMPT ? first
				: Math.min(first + attempt - 1, PAUSE_CAP_INTERVALS);
		long pause = kickIntervalMs * mult;
		reArmUntil = now + pause;
		// 重新计时:暂停结束后的头两发踢算新观察窗,不用旧的沉默时长立刻再触发
		lastAliveAt = now;
		releasesSinceAlive = 0;
		return reArmUntil;
	}

	/** 是否在暂停窗口内(踢循环据此跳过)。 */
	boolean paused(long now) {
		return now < reArmUntil;
	}

	/** 是否处于「接替期」:已判中断、尚未确认恢复(=接替保底的作用窗口,确认恢复即假)。 */
	boolean relaying() {
		return attempt > 0;
	}

	/** 距上次存活的沉默时长(仅日志用;enterReArm 会重打时间戳,须先取)。 */
	long silentMs(long now) {
		return now - lastAliveAt;
	}

	/** 当前尝试档(0=正常;仅日志/测试用)。 */
	int attempt() {
		return attempt;
	}

	/** 慢通道:沉默期内的释放次数(仅测试用)。 */
	int releasesSinceAlive() {
		return releasesSinceAlive;
	}

	/** 连续确认未结算的发数(日志/测试用)。 */
	int consecUnsettled() {
		return consecUnsettled;
	}
}
