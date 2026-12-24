package cn.oleda.find.localflight;

import net.minecraft.world.item.ItemStack;

/**
 * 起飞步行段的下落保护(2026-12-20,主人:「obfs扫描和选择落差保持20,开启男中音的无限落差寻路」)。
 *
 * <p>无限落差一开,Baritone 会规划从任意高度直接跳下;玩家不能自由落体(摔伤/丢装备是红线)。
 * 做法与落地后的步行段(FlightController#tickWalkToTarget)同一套:下落中自动展翼(限流 200ms)、
 * 滑翔中朝起飞点受控缓降、落地收翼交还 Baritone。这里只放可以单测的判定和算式,
 * 动 Minecraft 的部分在 LocalFlightManager。
 */
final class TakeoffWalkFallGuard {
	/** 竖直速度低于它、且已经掉了这么多格,才展翼(与落地步行段同一组阈值)。 */
	static final double OPEN_VELOCITY = -0.6;
	static final double OPEN_FALL_DISTANCE = 3;
	/** 两次展翼之间的最小间隔(ms)。 */
	static final long REOPEN_MS = 200;
	/** 滑翔时略微抬头(度)。 */
	static final float PITCH_DEG = -10f;
	/** 滑翔时朝目标的最大水平速度(格/秒);离目标越近越慢(距离 × 0.12)。 */
	static final double MAX_HORIZONTAL_SPEED = 3.0;
	/** 请求的下降速度(格/秒);实际值再由 safeSpeed 按离地高度收紧。 */
	static final double REQUESTED_DESCENT = 3.5;

	private TakeoffWalkFallGuard() {
	}

	/** 胸甲是不是能展开的鞘翅且没坏:只有这时才敢给起飞步行开无限落差。 */
	static boolean usableElytra(boolean isElytra, int maxDamage, int damage) {
		if (!isElytra) return false;
		return maxDamage <= 0 || (double) (maxDamage - damage) / maxDamage > GearCheck.ELYTRA_DURABILITY_MIN_PCT;
	}

	static boolean canGlideWith(ItemStack chest) {
		return chest != null && !chest.isEmpty()
				&& usableElytra(GearCheck.isElytraStack(chest), chest.getMaxDamage(), chest.getDamageValue());
	}

	/** 下落中是否该展翼(两次之间的限流由调用方按 {@link #REOPEN_MS} 控制)。 */
	static boolean shouldOpenElytra(double vy, double fallDistance) {
		return vy < OPEN_VELOCITY && fallDistance > OPEN_FALL_DISTANCE;
	}

	/** 滑翔缓降这一拍的速度 {x, y, z}:朝目标、水平不超过上限、竖直不超过限到的安全下降速度。 */
	static double[] glideVelocity(double dx, double dz, double cap) {
		double d = Math.hypot(dx, dz);
		double speed = Math.min(MAX_HORIZONTAL_SPEED, d * 0.12);
		double nx = d > 0.05 ? dx / d * speed : 0.0;
		double nz = d > 0.05 ? dz / d * speed : 0.0;
		return new double[]{nx, -cap, nz};
	}

	/** 朝目标的 yaw(度),与 FlightController.faceTowards 同式。 */
	static float yawTowards(double dx, double dz) {
		return (float) Math.toDegrees(Math.atan2(-dx, dz));
	}
}
