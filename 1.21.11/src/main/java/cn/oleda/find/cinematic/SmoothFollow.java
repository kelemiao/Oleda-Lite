package cn.oleda.find.cinematic;

/**
 * 进度条的「平滑跟随」:纯计算,不碰任何游戏状态,便于单测。
 *
 * <p>用户口径 2026-12-13:「进度条要实时按当前进度显示,非线性动画体现在移动过程的平移里,
 * 类似相机跟随鼠标的那种感觉」。所以目标值就是真实进度:一条直线匀速飞,目标就匀速前进。
 * 这里只在<b>时间</b>上做缓动 —— 两级串联的指数跟随(等价于临界阻尼弹簧):条从静止起步时
 * 速度沿 S 形爬到目标速度,目标停住时平滑停住,不过冲。以前是把缓动曲线套在进度数值上
 * (慢-快-慢),匀速飞行时条前半段慢、中段快、末段又慢(用户实测)。
 */
public final class SmoothFollow {
	/** 每级的速率(1 / 秒)。9:阶跃后约 0.43 秒走到 90%,匀速目标下落后约 0.22 秒。 */
	public static final double DEFAULT_RATE = 9.0;
	/** 单帧最长按多少秒算(卡顿、切回游戏):免得一帧吃掉整段动画。 */
	private static final double MAX_DT = 0.1;
	/** 目标停住后,离目标这么近就直接贴上去,不在末尾爬行。 */
	private static final double SNAP = 0.0005;

	private final double rate;
	/** 当前值;NaN = 还没有起点,下一次直接落到目标上。 */
	private double value = Double.NaN;
	/** 第一级的值(落后于目标),value 再追它。 */
	private double lead;
	/** 上一帧的目标值,用来判断目标这一帧有没有动。 */
	private double lastTarget;

	public SmoothFollow(double rate) {
		this.rate = rate;
	}

	/** 下一帧直接落到目标上(新航班开始时用:不从上一班的值滑回来)。 */
	public void reset() {
		value = Double.NaN;
	}

	public double value() {
		return value;
	}

	/** 推进一帧:朝 {@code target} 走 {@code dt} 秒。dt 非正(含 NaN)时原样返回。 */
	public double update(double target, double dt) {
		if (Double.isNaN(value)) {
			value = lead = lastTarget = target;
			return value;
		}
		if (!(dt > 0)) return value;
		boolean resting = target == lastTarget;
		lastTarget = target;
		double k = 1 - Math.exp(-Math.min(dt, MAX_DT) * rate);
		lead += (target - lead) * k;
		value += (lead - value) * k;
		// 只在目标停住以后贴(到站、被单调夹紧、悬停)。目标还在动时不能按差距贴:慢速航班
		// 每帧的差距都比阈值小,会被一帧一帧拽到目标上,跟随就没了。
		if (resting && Math.abs(target - value) < SNAP) value = lead = target;
		return value;
	}
}
