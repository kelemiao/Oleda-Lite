package cn.oleda.find.localflight;

/**
 * 节拍遥测（r9d 诊断，2026-12-13；r9e 加了短间隔分档和最近 12 拍的回看）：客户端相邻两拍的间隔。
 *
 * <p>为什么测它：内核的移动检查按「服务端一拍里收到几个位置包」定门槛——1 个包是
 * 客户端速度² − 服务端速度² &gt; 120000（够不着）；2 个包是 4·客户端² − 服务端² &gt; 160000，
 * 两者相等时正好 230.9 m/s，和实测的拉回线 231 对上。两个位置包落进服务端同一拍，要么是服务端
 * 那一拍变长了，要么是客户端自己的两拍挤在一起。这里只记客户端这一半：相邻两拍间隔不足
 * {@link #PAIR_MS} 算一次挤拍。
 *
 * <p>r9e：挤拍只认 45 ms 以内，可 46–49 ms 的短间隔同样可能让两个包落进服务端同一拍，而且拉回
 * 传送包到客户端时已经晚了几拍。所以每个窗再数 {@link #SHORT_MS} 以下的间隔各有多少，记位置跳变时
 * 把最近 {@link #RECENT} 拍的间隔原样带出。
 *
 * <p>只计数，不改任何行为。
 */
final class TickPace {
	/** 原版节拍一格 50 ms；相邻两拍不足 45 ms 算挤在一起。 */
	static final long PAIR_MS = 45L;
	/** mark() 回看「多久前挤过拍」的最长时间。 */
	private static final long PAIR_LOOKBACK_NS = 2_000_000_000L;
	/** 短间隔的三条线（毫秒），从紧到松。 */
	static final long[] SHORT_MS = {40L, 47L, 50L};
	/** 一拍比一格晚到这么多毫秒算一次卡顿。 */
	static final long HITCH_MS = 70L;
	/** mark() 带出的最近间隔个数。 */
	static final int RECENT = 12;

	private long lastStartNs = -1L;
	private long lastGapMs = -1L;
	private long lastPairNs = -1L;
	private long windowTicks;
	private long windowPairs;
	private long windowMinGapMs = -1L;
	private long windowMaxGapMs = -1L;
	private final long[] windowShort = new long[SHORT_MS.length];
	private long windowHitches;
	private final long[] recent = new long[RECENT];
	private int recentCount;

	/** 每一拍开头调一次（客户端主线程）。 */
	void onTickStart(long nowNs) {
		if (lastStartNs >= 0L) {
			long gapMs = (nowNs - lastStartNs) / 1_000_000L;
			lastGapMs = gapMs;
			windowTicks++;
			if (gapMs < PAIR_MS) {
				windowPairs++;
				lastPairNs = nowNs;
			}
			for (int i = 0; i < SHORT_MS.length; i++) {
				if (gapMs < SHORT_MS[i]) {
					windowShort[i]++;
				}
			}
			if (gapMs >= HITCH_MS) {
				windowHitches++;
			}
			if (windowMinGapMs < 0L || gapMs < windowMinGapMs) {
				windowMinGapMs = gapMs;
			}
			if (gapMs > windowMaxGapMs) {
				windowMaxGapMs = gapMs;
			}
			recent[recentCount % RECENT] = gapMs;
			recentCount++;
		}
		lastStartNs = nowNs;
	}

	/** 取走一窗的统计并清零；一窗里没有新拍时返回 null。 */
	String sample() {
		if (windowTicks == 0L) {
			return null;
		}
		StringBuilder s = new StringBuilder("ticks=").append(windowTicks)
				.append(" pairs=").append(windowPairs)
				.append(" gmin=").append(windowMinGapMs)
				.append(" gmax=").append(windowMaxGapMs);
		for (int i = 0; i < SHORT_MS.length; i++) {
			s.append(" lt").append(SHORT_MS[i]).append('=').append(windowShort[i]);
		}
		s.append(" hitch=").append(windowHitches);
		windowTicks = 0L;
		windowPairs = 0L;
		windowMinGapMs = -1L;
		windowMaxGapMs = -1L;
		java.util.Arrays.fill(windowShort, 0L);
		windowHitches = 0L;
		return s.toString();
	}

	/** 记位置跳变这一刻的节拍：上一拍的间隔、多久前挤过拍（ms，没挤过为 -1）、最近 12 拍的间隔（旧→新）。 */
	String mark(long nowNs) {
		long pairAgoMs = -1L;
		if (lastPairNs >= 0L && nowNs - lastPairNs <= PAIR_LOOKBACK_NS) {
			pairAgoMs = (nowNs - lastPairNs) / 1_000_000L;
		}
		StringBuilder s = new StringBuilder("gap=").append(lastGapMs).append(" pair_ago=").append(pairAgoMs);
		s.append(" gaps=");
		int n = Math.min(recentCount, RECENT);
		for (int i = n; i > 0; i--) {
			s.append(recent[(recentCount - i) % RECENT]);
			if (i > 1) {
				s.append(',');
			}
		}
		return s.toString();
	}
}
