package cn.oleda.find.localflight;

import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * 本地飞行补给(聊天指令驱动,无任何 API 调用):
 *
 * 修装备流程:
 * 1. msg 修理机器人 "!修装备" →
 * 2. bot 传送过来发 tpa 申请 → 自动同意(注意降落点:3x3 平台最中心) →
 * 3. 同意后立刻后退一格(离开 bot 落点,避免卡在 bot 身上) →
 * 4. 等待聊天关键词 "修装备完成" → 完成,返回 true。
 *
 * 取烟花流程:
 * 1. msg 修理机器人 "!取 烟花 <数量>" →
 * 2. 同 tpa 自动同意 + 后退一格 →
 * 3. bot 扔出烟花物品实体 → 自动寻路捡取(朝最近烟花 ItemEntity 移动) →
 * 4. 捡到预期数量(或超时) → 完成。
 *
 * 全程由 LocalFlightManager 主线程 tick 驱动;聊天发送/监听都走本地玩家连接。
 */
public final class ChatSupplyService {

	/** 修理完成关键词(图五:修装备完成：共用了 64 个附魔之瓶。)。 */
	public static final String REPAIR_DONE_KEYWORD = "修装备完成";

	/** 阶段。 */
	enum Phase { IDLE, MSG_SENT, WAIT_TPA, BACKING_UP, WAIT_DONE, COLLECTING, FINISHED, FAILED,
		/** 〇.9.17「自动补给」关闭时的挂起态:tick 恒 true,绝不发任何包,等玩家手动完成。 */
		MANUAL_WAIT }

	private Phase phase = Phase.IDLE;
	private String message = "";
	private final Minecraft mc;
	private final String botName;
	private final String fallbackBotName;
	/** 取烟花的期望数量(修装备模式=0)。 */
	private final int fireworkAmount;
	/** 已捡取数量。 */
	private int collected;
	private long phaseEnterAt;
	private long lastMsgAt;
	private long lastPickupTick;
	/** 同意 tpa 后的后退起始位置。 */
	private Vec3 preBackupPos;
	private final Consumer<String> log;

	public ChatSupplyService(Minecraft mc, String botName, String fallbackBotName, int fireworkAmount, Consumer<String> log) {
		this.mc = mc;
		this.botName = botName == null || botName.isBlank() ? "XMCBot01" : botName.trim();
		this.fallbackBotName = fallbackBotName == null || fallbackBotName.isBlank() ? "" : fallbackBotName.trim();
		this.fireworkAmount = fireworkAmount;
		this.log = log;
	}

	/** 〇.9.17 手动补给挂起实例:tick 恒 true、绝不发任何包,等玩家自行完成补给。
	 *  玩家按中断键/再按起飞键由 LocalFlightManager 退出 RESTOCK 态。 */
	public static ChatSupplyService manualWait(Minecraft mc, java.util.function.Consumer<String> log) {
		ChatSupplyService svc = new ChatSupplyService(mc, "", "", 0, log);
		svc.phase = Phase.MANUAL_WAIT;
		svc.message = "等待手动补给";
		return svc;
	}

	public boolean isFinished() {
		return phase == Phase.FINISHED;
	}

	public boolean isFailed() {
		return phase == Phase.FAILED;
	}

	public String message() {
		return message;
	}

	public int collected() {
		return collected;
	}

	/** 启动:发送 msg 指令。 */
	public void start() {
		sendMsg(fireworkAmount > 0 ? "!取 烟花 " + fireworkAmount : "!修装备");
		enter(Phase.MSG_SENT);
		message = "已发送指令,等待 tpa 申请";
	}

	private void enter(Phase p) {
		phase = p;
		phaseEnterAt = System.currentTimeMillis();
	}

	/** 聊天消息入口(LocalFlightManager.tick 里转发)。返回 true=本服务消费了该消息。 */
	public boolean onChatMessage(String text) {
		if (text == null) return false;
		switch (phase) {
			case WAIT_TPA -> {
				if (isTpaRequest(text)) {
					// 自动同意
					LocalPlayer p = mc.player;
					if (p != null) {
						p.connection.sendCommand("tpaccept");
						log.accept("已同意修理 bot 的 tpa,后退一格让位");
					}
					preBackupPos = mc.player != null ? mc.player.position() : null;
					enter(Phase.BACKING_UP);
					return true;
				}
			}
			case WAIT_DONE -> {
				if (text.contains(REPAIR_DONE_KEYWORD)) {
					log.accept("收到修装备完成提示");
					enter(Phase.FINISHED);
					return true;
				}
			}
			default -> { }
		}
		return false;
	}

	/** 每 tick 推进(主线程)。返回 false=终态(FINISHED/FAILED),由调用方收尾。 */
	public boolean tick() {
		long now = System.currentTimeMillis();
		LocalPlayer p = mc.player;
		if (p == null) {
			phase = Phase.FAILED;
			message = "玩家不存在";
			return false;
		}
		if (phase == Phase.MANUAL_WAIT) return true; // 手动补给挂起:不超时、不发包
		switch (phase) {
			case MSG_SENT -> {
				// 超时兜底:30s 没 tpa 申请就静默重发一次(仅首发播报),45s 判失败。
				// 〇.9.16:旧 15s 间隔连发刷屏(bot 离线时"已私聊 !修装备"×3),体验差。
				if (now - phaseEnterAt > 30_000L && now - lastMsgAt > 30_000L) {
					sendMsg(fireworkAmount > 0 ? "!取 烟花 " + fireworkAmount : "!修装备");
				}
				if (now - phaseEnterAt > 45_000L) {
					phase = Phase.FAILED;
					message = "机器人无响应(msg 未回)";
					return false;
				}
				// MSG_SENT 也可能错过 WAIT_TPA 的消息回调,这里兜底轮询聊天不可行,依赖 onChatMessage
			}
			case BACKING_UP -> {
				// 同意后后退一格:沿自身朝向反方向移动 1 格(每帧小步),1.5s 内完成
				if (preBackupPos == null) preBackupPos = p.position();
				Vec3 back = preBackupPos;
				Vec3 cur = p.position();
				Vec3 away = cur.subtract(back);
				if (away.horizontalDistance() < 1.0 && now - phaseEnterAt < 2000L) {
					// 用 deltaMovement 后退(不动视角)
					Vec3 dir = cur.subtract(back).normalize();
					if (dir.horizontalDistanceSqr() < 1e-4) {
						dir = new Vec3(-Math.sin(Math.toRadians(p.getYRot())), 0, Math.cos(Math.toRadians(p.getYRot())));
					}
					p.setDeltaMovement(dir.scale(0.15).add(0, p.getDeltaMovement().y, 0));
				} else {
					enter(fireworkAmount > 0 ? Phase.COLLECTING : Phase.WAIT_DONE);
				}
			}
			case COLLECTING -> {
				// 找最近的烟花 ItemEntity,朝它移动;捡到够数或 60s 超时结束
				ItemEntity target = nearestFirework(p);
				if (target != null) {
					Vec3 to = target.position().subtract(p.position());
					if (to.horizontalDistance() > 0.6) {
						Vec3 dir = to.normalize();
						p.setDeltaMovement(new Vec3(dir.x * 0.2, p.getDeltaMovement().y, dir.z * 0.2));
						p.setYRot((float) Math.toDegrees(Math.atan2(-dir.x, dir.z)));
					}
				}
				int have = countFireworks(p);
				if (have > lastPickupTick) {
					log.accept("烟花 " + lastPickupTick + " → " + have);
				}
				lastPickupTick = have;
				if (have >= fireworkAmount) {
					message = "烟花已捡齐 " + have;
					enter(Phase.FINISHED);
				} else if (now - phaseEnterAt > 60_000L) {
					message = "捡烟花超时,已有 " + have;
					enter(Phase.FINISHED); // 捡到多少算多少
				}
			}
			case WAIT_DONE -> {
				if (now - phaseEnterAt > 10 * 60_000L) {
					phase = Phase.FAILED;
					message = "等待修装备完成超时(10 分钟)";
					return false;
				}
			}
		}
		// 终态(FINISHED/FAILED)返回 false,由 LocalFlightManager 收尾——
		// 否则 RESTOCK 分支永远收不到结束信号,状态机卡死无法重飞
		return phase != Phase.FINISHED && phase != Phase.FAILED;
	}

	private boolean firstSendAnnounced;

	private void sendMsg(String content) {
		LocalPlayer p = mc.player;
		if (p == null) return;
		String bot = pickBot();
		// 〇.9.14 修复:必须走 sendCommand——sendChat 是「普通说话」包,前导斜杠会被服务端
		// 当文字原样发出(/msg 补给bot 全文进了公屏);sendCommand=指令包,命令不带斜杠。
		p.connection.sendCommand("msg " + bot + " " + content);
		lastMsgAt = System.currentTimeMillis();
		// 〇.9.16:仅首发播报到聊天栏,重发静默(失败会在超时处统一报"机器人无响应")
		if (!firstSendAnnounced) {
			firstSendAnnounced = true;
			log.accept("已私聊 " + bot + ": " + content);
		}
	}

	private String pickBot() {
		// 备用逻辑:首个 bot 两次无响应时换备用(简单按重试次数切换)
		long attempts = (System.currentTimeMillis() - phaseEnterAt) / 15_000L;
		return attempts >= 2 && !fallbackBotName.isBlank() ? fallbackBotName : botName;
	}

	private boolean isTpaRequest(String text) {
		return cn.oleda.find.FastArrivalClient.looksLikeTpaRequestToMe(text, botName)
				|| (!fallbackBotName.isBlank()
				&& cn.oleda.find.FastArrivalClient.looksLikeTpaRequestToMe(text, fallbackBotName));
	}

	private ItemEntity nearestFirework(LocalPlayer p) {
		ItemEntity best = null;
		double bestDist = Double.MAX_VALUE;
		for (Entity e : mc.level.entitiesForRendering()) {
			if (!(e instanceof ItemEntity item)) continue;
			ItemStack st = item.getItem();
			if (!st.is(Items.FIREWORK_ROCKET)) continue;
			double d = e.distanceToSqr(p);
			if (d < bestDist) {
				bestDist = d;
				best = item;
			}
		}
		return best;
	}

	private static int countFireworks(LocalPlayer p) {
		int n = 0;
		var items = p.getInventory().getNonEquipmentItems();
		for (int i = 0; i < items.size(); i++) {
			ItemStack st = items.get(i);
			if (!st.isEmpty() && st.is(Items.FIREWORK_ROCKET)) n += st.getCount();
		}
		ItemStack off = p.getOffhandItem();
		if (!off.isEmpty() && off.is(Items.FIREWORK_ROCKET)) n += off.getCount();
		return n;
	}
}
