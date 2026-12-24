package cn.oleda.find.localflight;

/**
 * 巡航速度塌陷检测（2026-10-10 首轮实机数据补丁，1.3.1）。
 *
 * <p>首轮实机（4 趟、100 踢）暴露：本服 spin 旗在每次释放时几乎恒真、耐久Δ 74% 假阴性
 * （完美飞行却报未结算）—— 两个旧信号对「服务器不认动量」这类失效都失灵；一趟真实发生的
 * 硬停（177→3 m/s、自然恢复花了 5s）完全没被检测到。本类以**速度本身**为信号：
 * 巡航远场（非逼近区）速度曾正常过（≥ {@link #ARM_MPS}），一旦跌破 collapseMps 并持续
 * collapseMs → 判定中断，调用方执行 enterReArm（接替保底随即抬速、快速重踢重启激流）。
 *
 * <p>纯逻辑（不碰 Minecraft），便于单测。
 */
final class CollapseWatch {

	/** 进入可判定态的速度门槛(m/s)：必须先正常飞过这么快，才谈得上「塌陷」。 */
	static final double ARM_MPS = 100.0;
	/** 逼近区（距目标 &lt; 本值）不判：那里减速是正常行为。 */
	static final double NEAR_DIST = 200.0;

	private boolean armed;
	private long lowSince;

	/**
	 * 每 tick 观测。返回 true = 本次判定吸合（调用方执行一次 enterReArm）。
	 * 吸合后内部计时已重置——同一段塌陷至少间隔 collapseMs 才可能再次吸合，
	 * 递进升级交给 KickReArm 的 attempt 机制。
	 */
	boolean observe(long now, double hvMps, double distXz, double collapseMps, long collapseMs) {
		if (hvMps >= ARM_MPS) {
			armed = true;
		}
		if (!armed || distXz < NEAR_DIST) {
			lowSince = 0;
			return false;
		}
		if (hvMps >= collapseMps) {
			lowSince = 0;
			return false;
		}
		if (lowSince == 0) {
			lowSince = now;
		}
		if (now - lowSince >= collapseMs) {
			lowSince = now;   // 重置计时：防每 tick 连发；仍在塌陷时由下一窗口再吸合
			return true;
		}
		return false;
	}

	/** 复位（测试/复用）。 */
	void reset() {
		armed = false;
		lowSince = 0;
	}
}
