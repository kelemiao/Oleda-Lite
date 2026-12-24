package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 激流中断自动重触发状态机单测(2026-09-19 慢通道;2026-10-10 加快速通道)。
 *
 * <p>口径来自实机日志与 RIPTIDE-SPEED-zh.md §5:健康飞行 spin 旗在每次释放时都在
 * (878 true / 395 false,false 全落在成串失效段),失效段连续 15+ 次不结算 ——
 * 慢通道「沉默超时 + 沉默期内 ≥2 发**已确认未结算**的释放」才判失效,单次哑火不算。
 * 「确认」口径:最新一发释放的结果永远未知(其 spin 最快 RTT+1 tick 才可见),判定时不计入
 * (2026-09-19 两轮独立评审:最初同 tick 计数会误判;改用计时宽限又因服务器参数
 * interval−hold=250ms < 宽限而令判定窗整体消失 —— 最终改为结构性排除最新一发)。
 *
 */
class KickReArmTest {

	/** 巡航服务器参数的踢间隔(800ms)。 */
	private static final long INTERVAL = 800;
	private static final long TIMEOUT = 2000;

	@Test
	void aliveFlightNeverTriggers() {
		KickReArm rc = new KickReArm(0);
		// 每 800ms 一次踢、每次释放后 spin 立即可见(健康飞行的实测形态)
		for (long t = 0; t <= 30_000; t += 100) {
			if (t % INTERVAL == 0) rc.noteRelease();
			if (t % INTERVAL == 100) rc.noteAlive(t);
			assertFalse(rc.shouldReArm(t, TIMEOUT, 2), "t=" + t);
		}
		assertEquals(0, rc.attempt());
	}

	@Test
	void silenceAloneIsNotEnoughWithoutReleases() {
		KickReArm rc = new KickReArm(0);
		rc.noteRelease();
		// 沉默 10s 但只踢过 1 次 → 不判失效
		assertFalse(rc.shouldReArm(10_000, TIMEOUT, 2));
	}

	@Test
	void releasesAloneAreNotEnoughWithoutSilence() {
		KickReArm rc = new KickReArm(0);
		rc.noteRelease();
		rc.noteRelease();
		// 两次释放但 spin 一秒前还活着 → 不判失效
		rc.noteAlive(1_000);
		assertFalse(rc.shouldReArm(1_300, TIMEOUT, 2));
	}

	@Test
	void newestReleaseOutcomeIsNeverCounted() {
		KickReArm rc = new KickReArm(0);
		rc.noteRelease();
		rc.noteRelease();
		// 沉默已超时、共 2 发释放,但最新一发的结果还不可知 → 只算 1 发确认 → 不判
		assertFalse(rc.shouldReArm(2_100, TIMEOUT, 2));
		rc.noteRelease();
		// 第 3 发落地后,前两发已确认未结算 → 判失效
		assertTrue(rc.shouldReArm(2_900, TIMEOUT, 2));
	}

	@Test
	void triggersAfterTimeoutAndConfirmedReleases() {
		KickReArm rc = new KickReArm(0);
		rc.noteRelease();
		assertFalse(rc.shouldReArm(900, TIMEOUT, 2));      // 沉默未到阈值
		rc.noteRelease();
		assertFalse(rc.shouldReArm(2_100, TIMEOUT, 2));    // 沉默到了,已确认的只有 1 发
		rc.noteRelease();
		assertTrue(rc.shouldReArm(2_200, TIMEOUT, 2));     // 2 发确认未结算 → 触发
	}

	// ── 2026-10-10 快速通道(耐久Δ) ────────────────────────────────────────

	@Test
	void settleDeltaConfirmsAliveAndClearsStreak() {
		KickReArm rc = new KickReArm(0);
		rc.noteRelease();
		rc.noteSettleDelta(0, 900);
		rc.noteRelease();
		assertTrue(rc.noteSettleDelta(1, 1_700));          // Δ≥1 → 存活证据
		assertEquals(0, rc.consecUnsettled());             // 连败清零
	}

	@Test
	void relayOnlyAfterEnterAndUntilAlive() {
		KickReArm rc = new KickReArm(0);
		assertFalse(rc.relaying());
		rc.enterReArm(100, INTERVAL, 1);
		assertTrue(rc.relaying());                         // 接替期 = 已判中断、未确认恢复
		rc.noteAlive(200);                                 // 恢复 → 接替结束
		assertFalse(rc.relaying());
	}

	// ── 暂停递进 ──────────────────────────────────────────────────────────

	@Test
	void pauseScalesWithAttemptsAndCaps() {
		KickReArm rc = new KickReArm(0);
		long a = rc.enterReArm(10_000, INTERVAL, 1);
		assertEquals(10_000 + 1 * INTERVAL, a);          // 第 1 次:1 个间隔(2026-10-10 加快)
		assertEquals(1, rc.attempt());
		long b = rc.enterReArm(20_000, INTERVAL, 1);
		assertEquals(20_000 + 2 * INTERVAL, b);          // 第 2 次:2 个间隔
		long c = rc.enterReArm(30_000, INTERVAL, 1);
		assertEquals(30_000 + 2 * INTERVAL, c);          // 封顶 2(1.3.5:长暂停只饿死踢,4→2)
		assertEquals(3, rc.attempt());
	}

	@Test
	void sustainedRefusalFallsBackToFirstPause() {
		KickReArm rc = new KickReArm(0);
		for (int i = 1; i <= 4; i++) {
			rc.enterReArm(i * 1_000L, INTERVAL, 1);
		}
		assertEquals(4, rc.attempt());
		// 第 5 次起视作「持续拒绝态」→ 回落首试档,保持踢流抢恢复窗口(1.3.5)
		assertEquals(10_000 + 1 * INTERVAL, rc.enterReArm(10_000, INTERVAL, 1));
		assertEquals(5, rc.attempt());
		assertEquals(20_000 + 1 * INTERVAL, rc.enterReArm(20_000, INTERVAL, 1));
	}

	@Test
	void firstPauseOverrideRespectsCap() {
		KickReArm rc = new KickReArm(0);
		// firstPause=2 且封顶 2 → 全程 2 个间隔
		assertEquals(1_000 + 2 * INTERVAL, rc.enterReArm(1_000, INTERVAL, 2));
		assertEquals(2_000 + 2 * INTERVAL, rc.enterReArm(2_000, INTERVAL, 2));
		assertEquals(3_000 + 2 * INTERVAL, rc.enterReArm(3_000, INTERVAL, 2));
	}

	@Test
	void pausedBlocksUntilDeadline() {
		KickReArm rc = new KickReArm(0);
		long until = rc.enterReArm(1_000, INTERVAL, 1);   // until = 1800
		assertTrue(rc.paused(1_000));
		assertTrue(rc.paused(until - 1));
		assertFalse(rc.paused(until));
		// 暂停期内即使条件满足也不触发
		assertFalse(rc.shouldReArm(until - 1, TIMEOUT, 2));
	}

	@Test
	void aliveDuringPauseCancelsItAndReportsRecovery() {
		KickReArm rc = new KickReArm(0);
		rc.enterReArm(1_000, INTERVAL, 1);               // until = 1800
		assertTrue(rc.paused(1_500));
		assertTrue(rc.noteAlive(1_500));                 // 暂停中恢复 → 报告 + 暂停立即作废
		assertFalse(rc.paused(1_500));
		assertEquals(0, rc.attempt());
		// 再次进入重触发 → 尝试档从 1 重计;该段第一次恢复仍要报,之后不再报
		rc.enterReArm(5_000, INTERVAL, 1);
		assertEquals(1, rc.attempt());
		assertTrue(rc.noteAlive(5_500));
		assertFalse(rc.noteAlive(6_000));                // 正常飞行每 tick 都在观测 → 不反复报
	}

	@Test
	void attemptResetsAfterIdleWindow() {
		KickReArm rc = new KickReArm(0);
		rc.enterReArm(1_000, INTERVAL, 1);
		rc.enterReArm(2_000, INTERVAL, 1);
		assertEquals(2, rc.attempt());
		// 超过 60s 没有再次触发 → 尝试档清零,下次从最短暂停重试
		long far = 2_000 + KickReArm.ATTEMPT_RESET_MS + 1;
		assertEquals(far + 1 * INTERVAL, rc.enterReArm(far, INTERVAL, 1));
		assertEquals(1, rc.attempt());
	}

	@Test
	void reArmRestartsObservationWindow() {
		KickReArm rc = new KickReArm(0);
		rc.noteRelease();
		rc.noteRelease();
		rc.enterReArm(3_000, INTERVAL, 1);               // 触发后重新计时,until = 3800
		assertEquals(0, rc.releasesSinceAlive());
		// 暂停刚结束:沉默从重触发时刻起算,还没到阈值 → 不再触发
		long until = 3_000 + 1 * INTERVAL;
		assertFalse(rc.shouldReArm(until, TIMEOUT, 2));
		// 重踢又连哑:两发里只算 1 发确认,第三发落地才允许下一次重触发(递进档)
		rc.noteRelease();
		rc.noteRelease();
		assertFalse(rc.shouldReArm(6_000, TIMEOUT, 2));
		rc.noteRelease();
		assertTrue(rc.shouldReArm(6_000, TIMEOUT, 2));
	}
}
