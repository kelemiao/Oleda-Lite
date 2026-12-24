package cn.oleda.find.localflight;

/**
 * 起飞点区块保留(用户 2026-09-13 要求的"缓存起飞点地图数据包")。
 *
 * **能力边界(务必先读)**:Minecraft 客户端的 {@code ClientChunkCache} 存储是**以玩家为中心**
 * 的方格,半径即视距;{@code replaceWithPacketData} 对格外的坐标算不出下标、直接忽略。
 * 所以"飞远之后把起飞点的区块再塞回渲染管线"在客户端是不可能实现的——数据可以留着,
 * 但没有地方放。能做的只有**别让服务端把它忘掉**(拦截 ForgetLevelChunk),而这最多把
 * 保留窗口撑到视距那么大(默认视距 32 → 512 格)。
 *
 * 因此本类的定位是**尽力而为的延长**,不是"全程缓存":
 *  - 巡航锁定段真正保证画面不空的是那张**定格照片**(静态图,与区块加载完全无关);
 *  - 本类负责的是照片尚未就绪、或拍照失败降级直播时的兜底,以及拉近时地形的连续性。
 *
 * 超出视距后地形仍会被丢弃——这是客户端架构决定的,不是本类的缺陷。
 */
public final class TakeoffChunkPin {

	/** 保留半径(区块):起飞时按**当时实际加载的范围**取,即有效视距。 */
	private static volatile int pinRadius = 6;

	private static volatile int anchorChunkX = Integer.MIN_VALUE;
	private static volatile int anchorChunkZ = Integer.MIN_VALUE;
	/** 起飞点所在维度:不判维度的话,在任一维度布防会挡住**所有**维度的区块卸载。 */
	private static volatile String anchorDimension = null;
	private static volatile boolean active;

	private TakeoffChunkPin() {
	}

	/**
	 * 起飞时布防:以起飞点所在区块为中心保留。
	 * radiusChunks 传**起飞那一刻的有效视距**——用户要求"起飞时加载了多少地形就缓存多少",
	 * 而不是拍一个固定的小半径(旧版写死 6,只有视距的一半不到)。
	 */
	public static void pin(double worldX, double worldZ, String dimension, int radiusChunks) {
		anchorChunkX = (int) Math.floor(worldX) >> 4;
		anchorChunkZ = (int) Math.floor(worldZ) >> 4;
		anchorDimension = dimension;
		pinRadius = Math.max(1, radiusChunks);
		active = true;
	}

	/** 流程结束/中断时解除(必须无条件调,否则会一直挡住服务端的正常卸载)。 */
	public static void clear() {
		active = false;
	}

	/** 该区块是否属于起飞点保留区(为真则拦截服务端的 ForgetLevelChunk)。 */
	public static boolean shouldKeep(int chunkX, int chunkZ, String dimension) {
		if (!active) return false;
		if (anchorDimension == null || dimension == null || !anchorDimension.equals(dimension)) return false;
		return Math.abs(chunkX - anchorChunkX) <= pinRadius
				&& Math.abs(chunkZ - anchorChunkZ) <= pinRadius;
	}
}
