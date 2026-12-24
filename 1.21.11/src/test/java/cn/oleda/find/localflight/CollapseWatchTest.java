package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 速度塌陷检测单测（1.3.1，首轮实机数据补丁）。
 *
 * <p>口径来自 2026-10-10 首轮实机四趟：健康巡航释放时刻速度 131-260 m/s；真实发生过的
 * 「服务器不认动量」硬停为 177→3 m/s（&lt;1s 内）、恢复靠自然重加速约 5s。所以
 * 「曾 ≥100 → 跌破 40 持续 ≥600ms」的判据分离度充足；逼近区（&lt;200 格）低速属正常减速，
 * 不判。
 */
class CollapseWatchTest {

	private static final double MPS = 40;   // collapseMps
	private static final long MS = 600;     // collapseMs

	@Test
	void notArmedUntilNormalSpeed() {
		CollapseWatch w = new CollapseWatch();
		// 起飞爬升段一直低速：未武装 → 永不触发（哪怕低速远超窗口）
		for (long t = 0; t <= 5_000; t += 50) {
			assertFalse(w.observe(t, 30, 3000, MPS, MS), "t=" + t);
		}
	}

	@Test
	void triggersAfterSustainedLow() {
		CollapseWatch w = new CollapseWatch();
		w.observe(0, 200, 3000, MPS, MS);                    // 武装
		assertFalse(w.observe(1_000, 30, 3000, MPS, MS));    // 跌落起算
		assertFalse(w.observe(1_500, 30, 3000, MPS, MS));    // 未满 600ms
		assertTrue(w.observe(1_600, 30, 3000, MPS, MS));     // 满窗 → 吸合
		// 吸合后计时重置：同一段塌陷要再等一个窗口（防每 tick 连发；递进由 reArm attempt 管）
		assertFalse(w.observe(1_700, 30, 3000, MPS, MS));
		assertFalse(w.observe(2_100, 30, 3000, MPS, MS));
		assertTrue(w.observe(2_200, 30, 3000, MPS, MS));
	}

	@Test
	void briefDipDoesNotTrigger() {
		CollapseWatch w = new CollapseWatch();
		w.observe(0, 200, 3000, MPS, MS);
		assertFalse(w.observe(1_000, 30, 3000, MPS, MS));
		assertFalse(w.observe(1_400, 30, 3000, MPS, MS));    // 只低 400ms
		assertFalse(w.observe(1_450, 180, 3000, MPS, MS));   // 恢复 → 计时清零
		assertFalse(w.observe(2_000, 30, 3000, MPS, MS));    // 重新起算
		assertFalse(w.observe(2_500, 30, 3000, MPS, MS));
		assertTrue(w.observe(2_600, 30, 3000, MPS, MS));
	}

	@Test
	void recoveryResetsTimer() {
		CollapseWatch w = new CollapseWatch();
		w.observe(0, 200, 3000, MPS, MS);
		w.observe(1_000, 30, 3000, MPS, MS);
		w.observe(1_400, 60, 3000, MPS, MS);                 // 回到阈值上（未武装门槛以下也算恢复）
		assertFalse(w.observe(2_000, 30, 3000, MPS, MS));
		assertTrue(w.observe(2_600, 30, 3000, MPS, MS));
	}

	@Test
	void nearTargetSuppressed() {
		CollapseWatch w = new CollapseWatch();
		w.observe(0, 200, 3000, MPS, MS);
		// 逼近区低速是正常减速：一直不触发
		for (long t = 1_000; t <= 4_000; t += 100) {
			assertFalse(w.observe(t, 10, 150, MPS, MS), "t=" + t);
		}
	}
}
