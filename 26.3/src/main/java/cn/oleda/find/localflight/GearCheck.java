package cn.oleda.find.localflight;

import cn.oleda.find.config.SettingModes;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/**
 * 本地飞行装备检查(参照 bot elytra-pilot verifyElytraGear / equipment-safety listOwnedItems 的全槽位教训):
 * 扫描主背包 + 背包条 + 全部穿戴槽 + 副手 + 主手,绝不只看 items() 主背包区。
 *
 * 需求(用户定义):
 * 1. 至少 1 个带经验修补(Mending)的鞘翅;
 * 2. 带 激流强化 + 经验修补 + 耐久III 的三叉戟；
 *    选择飞行模式=自动/三叉戟时按此判定，烟花档改用鞘翅+烟花推进。
 *
 * 纯静态逻辑,便于单测(扫描函数与 world 解耦)。
 */
public final class GearCheck {

	/**
	 * The server's authoritative "激流强化" enchantment. Its localized tooltip
	 * may resolve differently between clients/resource packs, but the registry
	 * id is stable. Vanilla minecraft:riptide must not match this marker.
	 */
	static final String EMPOWERED_RIPTIDE_ENCHANTMENT_ID = "momo:riptide";

	/** 三叉戟耐久红线 5%(250 上限 → 13),与 bot 一致。 */
	public static final double DURABILITY_MIN_PCT = 0.05;
	/** 鞘翅耐久红线 5%(432 上限)。 */
	public static final double ELYTRA_DURABILITY_MIN_PCT = 0.05;
	/** 烟花航程覆盖(米/发)与 15% 余量,与 bot FIREWORK_COVERAGE_BLOCKS 一致。 */
	public static final int FIREWORK_COVERAGE_BLOCKS = 1800;
	public static final double FIREWORK_MARGIN = 1.15;
	/** 应急触发:飞行中烟花剩余 < 5 发进入应急降落。 */
	public static final int FIREWORK_EMERGENCY_THRESHOLD = 5;

	/** 鞘翅判定(〇.9.17):原版鞘翅,或服务器「装备融合」件——任意物品带
	 *  minecraft:equippable 组件且 asset 指向 minecraft:elytra(如「下界合金胸甲+鞘翅」
	 *  融合甲,物品 ID 仍是 netherite_chestplate)。这类件可滑翔,等价鞘翅。 */
	public static boolean isElytraStack(ItemStack stack) {
		if (stack.is(Items.ELYTRA)) return true;
		net.minecraft.world.item.equipment.Equippable eq = stack.get(DataComponents.EQUIPPABLE);
		return eq != null && eq.assetId().isPresent()
				&& "elytra".equals(eq.assetId().get().identifier().getPath());
	}

	/**
	 * 这把鞘翅是否满足「飞行候选」口径：耐久 &gt; 5% 且有经验修补 ——
	 * 与 {@link #check} 选翅的过滤条件一致，供 {@code LocalFlightManager.ensureElytraWorn}
	 * 判断「穿着的这把能不能直接用」。
	 */
	public static boolean isWorthyElytra(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !isElytraStack(stack)) return false;
		int max = stack.getMaxDamage();
		double pct = max <= 0 ? 1.0 : (double) (max - stack.getDamageValue()) / max;
		if (pct <= ELYTRA_DURABILITY_MIN_PCT) return false;
		ItemEnchantments en = stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
		Holder<Enchantment> mending = holderOf(Enchantments.MENDING);
		return mending != null && en.getLevel(mending) > 0;
	}

	/** 检查结论。 */
	public static final class Result {
		public boolean ok;
		/** riptide=激流三叉戟模式, firework=烟花模式 */
		public String mode = "";
		public final List<String> problems = new ArrayList<>();
		/** 选中的鞘翅槽位(-1=未选)。 */
		public int elytraSlot = -1;
		/** 选中的三叉戟槽位(-1=未选)。 */
		public int tridentSlot = -1;
		/** 烟花总发数(烟花模式)。 */
		public int fireworkCount;
		/** 需要的烟花数(烟花模式)。 */
		public int fireworkNeeded;
		/** 判定证据(三叉戟槽位/耐久、烟花数)——写日志用，回答「为什么走了烟花」。 */
		public String note = "";
	}

	/**
	 * @param ignored 仅保留构造签名，兼容旧版调用点。判定不再读取可变的
	 *                Tooltip 文本或设置关键词，必须使用服务器注册表附魔 ID。
	 * @deprecated use {@link #GearCheck()}
	 */
	@Deprecated
	public GearCheck(String ignored) {
	}

	public GearCheck() {
	}

	/**
	 * 全槽位扫描并判定。distance 为直线距离(米)。
	 * 槽位编号使用 Inventory.非装备区 + 装备区约定:0-35 主背包,36-39 穿戴,40 副手,45 身体甲。
	 */
	public Result check(LocalPlayer player, double distance) {
		return check(player, distance, SettingModes.FLIGHT_AUTO);
	}

	/**
	 * @param preference 选择飞行模式:自动(三叉戟优先,否则烟花)/ 三叉戟 / 烟花。
	 *                   三叉戟档没有合格三叉戟时判不通过并报三叉戟原因,不退回烟花;
	 *                   烟花档不看三叉戟(烟花不够照常报「烟花不足」)。
	 */
	public Result check(LocalPlayer player, double distance, int preference) {
		Result r = new Result();
		int preferenceMode = SettingModes.normalizeFlightMode(preference);
		List<StackInfo> stacks = collectStacks(player);

		// 1) 带经验修补的鞘翅(优先当前穿戴的)
		StackInfo elytra = null;
		for (StackInfo s : stacks) {
			if (!s.isElytra || s.durabilityPct() <= ELYTRA_DURABILITY_MIN_PCT) continue;
			if (s.enchantLevel(holderOf(Enchantments.MENDING)) <= 0) continue;
			if (s.worn) { elytra = s; break; }
			if (elytra == null || elytra.worn) elytra = s;
		}
		if (elytra == null) {
			r.problems.add("缺少带经验修补的鞘翅(耐久需 >5%)");
		} else {
			r.elytraSlot = elytra.slot;
		}

		// 1.5) 烟花统计先行(诊断与退化分支都要用)
		int fireworks = 0;
		for (StackInfo s : stacks) {
			if (s.isFirework) fireworks += s.count;
		}
		// 1.6) 判定证据：把所有三叉戟的槽位/耐久列出来 —— 2026-09-24 用户反馈
		//      「明明有激流强化三叉戟却走了烟花」,日志里必须有据可查:
		//      是「没扫到三叉戟」还是「耐久 ≤5% 被红线挡下」。
		StringBuilder triNote = new StringBuilder();
		double bestTridentPct = -1;
		for (StackInfo s : stacks) {
			if (!s.isTrident) continue;
			if (triNote.length() > 0) triNote.append(", ");
			triNote.append("slot").append(s.slot).append(' ')
					.append(String.format(java.util.Locale.ROOT, "%.0f%%", s.durabilityPct() * 100))
					.append(s.held ? "(主手)" : s.worn ? "(穿戴)" : "")
					.append(" ench[").append(s.enchantSummary()).append(']');
			if (s.durabilityPct() > bestTridentPct) bestTridentPct = s.durabilityPct();
		}
		String triText = triNote.length() == 0 ? "未发现" : triNote.toString();

		// 2a) 激流强化三叉戟
		// 本服「激流强化」是独立特殊附魔,原版 riptide 等级可能恒为 0(bot elytra-pilot 实录),
		// 判据与 bot findBestRiptideTrident 同口径:存在耐久高于红线的三叉戟即可用,不验原版激流等级。
		StackInfo trident = null;
		List<String> bestTridentProblems = List.of();
		for (StackInfo s : stacks) {
			if (!s.isTrident) continue;
			List<String> problems = tridentRequirementProblems(
					isEmpowered(s),
					s.enchantLevel(holderOf(Enchantments.MENDING)),
					s.enchantLevel(holderOf(Enchantments.UNBREAKING)),
					s.durabilityPct());
			if (!problems.isEmpty()) {
				if (bestTridentProblems.isEmpty()) bestTridentProblems = problems;
				continue;
			}
			if (s.held) { trident = s; break; }
			if (trident == null || trident.held) trident = s;
		}
		// 2026-12-23:推进方式由「选择飞行模式」决定——自动=三叉戟优先否则烟花,三叉戟=强制激流,烟花=强制烟花。
		String wanted = GearCheckMode.choose(preferenceMode, trident != null);
		if ("riptide".equals(wanted)) {
			r.mode = "riptide";
			r.note = "三叉戟[" + triText + "] 烟花=" + fireworks + "发";
			if (trident == null) {
				// 三叉戟档没有合格三叉戟:报原因并判不通过,不退回烟花。
				r.problems.add(bestTridentPct >= 0
						? "没有符合本地飞行要求的三叉戟: " + String.join("、", bestTridentProblems)
						: "没有符合本地飞行要求的三叉戟: 身上没有三叉戟");
				r.ok = false;
				return r;
			}
			r.tridentSlot = trident.slot;
			r.ok = elytra != null;
			return r;
		}

		// 2b) 烟花模式:自动档没有合格三叉戟,或玩家选了「烟花」
		int needed = (int) Math.ceil(distance / FIREWORK_COVERAGE_BLOCKS * FIREWORK_MARGIN);
		r.fireworkCount = fireworks;
		r.fireworkNeeded = Math.max(needed, 1);
		r.mode = "firework";
		r.note = "三叉戟[" + triText + "] 烟花=" + fireworks + "发";
		if (preferenceMode == SettingModes.FLIGHT_AUTO && bestTridentPct >= 0) {
			r.problems.add("没有符合本地飞行要求的三叉戟: "
					+ String.join("、", bestTridentProblems));
		} else if (fireworks < r.fireworkNeeded) {
			// 没有"激流+强化"三叉戟:记录原因,烟花模式可用
			r.problems.add("烟花不足: 需要 " + r.fireworkNeeded + " 发, 现有 " + fireworks
					+ " 发(或补齐 激流强化+经验修补+耐久III 三叉戟)");
		}
		r.ok = elytra != null && fireworks >= r.fireworkNeeded;
		return r;
	}

	/** @deprecated 旧布尔入口:false=自动,true=烟花;新代码传「选择飞行模式」档位。 */
	@Deprecated
	public Result check(LocalPlayer player, double distance, boolean preferFirework) {
		return check(player, distance,
				preferFirework ? SettingModes.FLIGHT_FIREWORK : SettingModes.FLIGHT_AUTO);
	}

	static List<String> tridentRequirementProblems(boolean empowered, int mendingLevel,
	                                               int unbreakingLevel, double durabilityPct) {
		List<String> problems = new ArrayList<>();
		if (!empowered) problems.add("缺少激流强化");
		if (mendingLevel <= 0) problems.add("缺少经验修补");
		if (unbreakingLevel < 3) problems.add("耐久附魔低于 III");
		if (durabilityPct <= DURABILITY_MIN_PCT) problems.add("三叉戟耐久不高于 5%");
		return problems;
	}

	/** 飞行中应急判定:耐久 <5% 或烟花 <5 发。返回 null=无需应急。 */
	public String emergencyReason(LocalPlayer player) {
		List<StackInfo> stacks = collectStacks(player);
		boolean hasUsableTrident = false;
		int fireworks = 0;
		for (StackInfo s : stacks) {
			if (s.isElytra && s.worn && s.durabilityPct() <= ELYTRA_DURABILITY_MIN_PCT) {
				return "鞘翅耐久低于 5%";
			}
			if (s.isTrident) {
				boolean required = tridentRequirementProblems(
						isEmpowered(s),
						s.enchantLevel(holderOf(Enchantments.MENDING)),
						s.enchantLevel(holderOf(Enchantments.UNBREAKING)),
						s.durabilityPct()).isEmpty();
				if (!required && s.durabilityPct() <= DURABILITY_MIN_PCT) {
					// 只有「正拿在手上」的那把断了才算应急 —— 飞行期间三叉戟在主手
					// (FlightController 踢循环读 getMainHandItem)。旧实现扫全部三叉戟,
					// 背包里一把用废的备用矛 = 一起飞就应急,整趟作废(评审 2026-09-23 抓出)。
					if (s.held) return "三叉戟耐久低于 5%";
				} else if (required) {
					hasUsableTrident = true;
				}
			}
			if (s.isFirework) fireworks += s.count;
		}
		if (hasUsableTrident) return null; // 激流模式不消耗烟花
		if (fireworks < FIREWORK_EMERGENCY_THRESHOLD) return "烟花剩余不足 " + FIREWORK_EMERGENCY_THRESHOLD + " 发";
		return null;
	}

	// ── 附魔/强化判定 ──────────────────────────────────────────────────────
	/** 通过玩家所在 level 的注册表把附魔 ResourceKey 解析为 Holder(运行期才有注册表)。 */
	private static Holder<Enchantment> holderOf(net.minecraft.resources.ResourceKey<Enchantment> key) {
		LocalPlayer p = net.minecraft.client.Minecraft.getInstance().player;
		if (p == null) return null;
		return p.level().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
				.get(key).orElse(null);
	}

	/** 激流强化只认服务端同步的注册表附魔 ID，显示名与本地化文本不参与判定。 */
	private boolean isEmpowered(StackInfo s) {
		return s.hasEmpoweredEnchantment;
	}

	/**
	 * Server-authoritative enchant id check. `momo:riptide` is the custom
	 * "激流强化" enchant; vanilla `minecraft:riptide` is only the base riptide
	 * enchant and cannot satisfy the local-flight requirement by itself.
	 */
	static boolean isEmpoweredEnchantment(String registeredName, int level) {
		return level > 0
				&& registeredName != null
				&& EMPOWERED_RIPTIDE_ENCHANTMENT_ID.equalsIgnoreCase(registeredName.trim());
	}

	// ── 全槽位收集 ─────────────────────────────────────────────────────────

	static final class StackInfo {
		final int slot;
		/** 穿在身上（胸甲槽）—— 鞘翅的「在用」判据。 */
		final boolean worn;
		/** 拿在主手 —— 三叉戟的「在用」判据（飞行期间踢循环读 getMainHandItem）。 */
		final boolean held;
		final boolean isElytra;
		final boolean isTrident;
		final boolean isFirework;
		final int count;
		final int damage;
		final int maxDamage;
		final ItemEnchantments enchantments;
		final boolean hasEmpoweredEnchantment;

		StackInfo(int slot, boolean worn, boolean held, ItemStack stack) {
			this.slot = slot;
			this.worn = worn;
			this.held = held;
			this.isElytra = isElytraStack(stack);
			this.isTrident = stack.is(Items.TRIDENT);
			this.isFirework = stack.is(Items.FIREWORK_ROCKET);
			this.count = stack.getCount();
			this.damage = stack.getDamageValue();
			this.maxDamage = stack.getMaxDamage();
			this.enchantments = stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
			// 飞行中应急检测隔拍就要收集一遍全背包,这里尽量不产生垃圾:没附魔的不进循环,
			// 有附魔的找到「激流强化」就停;摘要等真要写判定日志时再拼(见 enchantSummary)。
			boolean empowered = false;
			if (!enchantments.isEmpty()) {
				for (var entry : enchantments.entrySet()) {
					String id = entry.getKey().getRegisteredName();
					if (isEmpoweredEnchantment(id, entry.getIntValue())) {
						empowered = true;
						break;
					}
				}
			}
			this.hasEmpoweredEnchantment = empowered;
		}

	/** 附魔摘要(附魔 id=等级,逗号分隔):只有 {@link GearCheck#check} 写判定证据时要,用到才拼。 */
	String enchantSummary() {
		StringBuilder summary = new StringBuilder();
		for (var entry : enchantments.entrySet()) {
			if (summary.length() > 0) summary.append(',');
			summary.append(entry.getKey().getRegisteredName()).append('=').append(entry.getIntValue());
		}
		return summary.toString();
	}

		int enchantLevel(Holder<Enchantment> key) {
			return key == null ? 0 : enchantments.getLevel(key);
		}

		double durabilityPct() {
			return maxDamage <= 0 ? 1.0 : (double) (maxDamage - damage) / maxDamage;
		}
	}

	/** 收集玩家所有槽位(主背包36 + 穿戴4 + 副手 + 主手单独收)。 */
	static List<StackInfo> collectStacks(LocalPlayer player) {
		List<StackInfo> out = new ArrayList<>();
		var inv = player.getInventory();
		// 主背包(含背包条):非装备区
		var nonEquip = inv.getNonEquipmentItems();
		for (int i = 0; i < nonEquip.size(); i++) {
			ItemStack st = nonEquip.get(i);
			if (!st.isEmpty()) out.add(new StackInfo(i, false, false, st));
		}
		// 穿戴 + 副手（跳过 MAINHAND：它在 values() 里也会出现，会与下面单独收的那条重复，
		// 且旧实现把它的 slot 落成 -1、equipped=true —— 主手物品被收两次还标错槽位，
		// 评审 2026-09-23 抓出。主手在下面单独收一次）
		for (EquipmentSlot es : EquipmentSlot.values()) {
			if (es == EquipmentSlot.MAINHAND) continue;
			ItemStack st = player.getItemBySlot(es);
			if (!st.isEmpty()) {
				int slot = switch (es) {
					case HEAD -> 36;
					case CHEST -> 37;
					case LEGS -> 38;
					case FEET -> 39;
					case OFFHAND -> 40;
					case BODY -> 45;
					default -> -1;
				};
				out.add(new StackInfo(slot, es == EquipmentSlot.CHEST, false, st));
			}
		}
		// 主手（它的真实背包槽在 nonEquip 里已经收过一条；这条带着 held 标记，
		// 是「正在用」的判据 —— slot 用 -2 表示「主手」这个虚拟位）
		ItemStack main = player.getMainHandItem();
		if (!main.isEmpty()) out.add(new StackInfo(-2, false, true, main));
		return out;
	}
}
