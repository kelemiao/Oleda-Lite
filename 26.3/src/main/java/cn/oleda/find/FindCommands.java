package cn.oleda.find;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import cn.oleda.find.config.SettingModes;
import cn.oleda.find.render.ConnectionLineRenderer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/**
 * 客户端命令（/xfind）：纯本地执行，单人与多人服务器通用。
 *
 * <p>设计要点：
 * <ul>
 *   <li>Brigadier 只挂一个 greedyString 参数，中文树在本类手工分发：
 *       标记、快速到达、查找、隐藏标记、设置、重试；</li>
 *   <li>类型候选：中文名优先（悬停提示原 id），英文 id 次位；</li>
 *   <li>命令树启动即注册；离线数据未就绪时补全退化为根词、执行给出可见提示。</li>
 * </ul>
 */
public final class FindCommands {

	private static boolean scanActive;
	/** 快速到达上下文:2 分钟内的 标记/查找 结果(候选按距离排序),供 bare 快速到达与 1/2/3/4 选择。 */
	private record QuickArrivalCandidate(String name, int x, int y, int z) {}
	private static final long QUICK_CTX_TTL_MS = 120_000L;
	private static long quickCtxAt;
	private static String quickCtxSource = "";
	private static java.util.List<QuickArrivalCandidate> quickCtx = java.util.List.of();
	/** 候选标注缓存:后台线程整表重算后原子替换,主线程只读,永不扫描。 */
	private static volatile java.util.Map<String, String> quickEtaCache = java.util.Map.of();
	private static final java.util.concurrent.atomic.AtomicBoolean quickPrefetchBusy = new java.util.concurrent.atomic.AtomicBoolean(false);
	private static volatile double prefetchLastX = Double.NaN;
	private static volatile double prefetchLastZ = Double.NaN;
	private static volatile long prefetchLastAt;
	private static final java.util.Set<String> lastScanKeys = new java.util.LinkedHashSet<>();
	private static int scanCooldown;
	private static double lastScanX, lastScanZ;
	/** 实时/单次扫描只关心身边目标：半径预过滤，避免每次触发都对全量结构排序（卡顿根源）。 */
	private static final double SCAN_RADIUS = 2048.0;
	private FindCommands() {
	}

	static List<String> rootLabels() {
		return List.of("标记", "快速到达", "查找", "隐藏标记", "设置");
	}

	private record Completion(int replacementStart, List<String> labels) {
	}

	static Suggestions orderedSuggestions(String input, int replacementStart, List<String> labels) {
		StringRange range = StringRange.between(replacementStart, input.length());
		List<Suggestion> suggestions = new ArrayList<>(labels.size());
		for (String label : labels) suggestions.add(new Suggestion(range, label));
		return new Suggestions(range, List.copyOf(suggestions));
	}

	/** 启动即注册；数据未就绪时补全退化为根词、执行给出可见提示。 */
	public static void register(FindConfig config) {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			SuggestionProvider<FabricClientCommandSource> commandSuggestions = (ctx, builder) -> {
				WorldgenData data = OledaFind.data();
				CommandTargets targets = data == null ? null
						: CommandTargets.build(data, OledaFind.catalog(), OledaFind.names(), OledaFind.biomes());
				Completion completion = complete(builder.getRemaining(), targets, config);
				Suggestions result = orderedSuggestions(builder.getInput(),
						builder.getStart() + completion.replacementStart(), completion.labels());
				return CompletableFuture.completedFuture(result);
			};

            dispatcher.register(literal("oledaresources").executes(ctx -> {
                ResourceUpdates.openFolder();
                ctx.getSource().sendFeedback(net.minecraft.network.chat.Component.literal(
                        "[Oleda] 导入目录：config/oleda/resource-import。放入 .oledapack 后保持在线。"));
                return 1;
            }));
			dispatcher.register(literal("xfind")
					.then(argument("command", StringArgumentType.greedyString())
							.suggests(commandSuggestions).executes(FindCommands::commandCmd))
			);
		});
	}

	private static Completion complete(String raw, CommandTargets targets, FindConfig config) {
		int firstSpace = firstWhitespace(raw);
		if (firstSpace < 0) {
			String query = raw.trim();
			if (rootLabels().contains(query)) return new Completion(0, List.of(query));
			return new Completion(0, rootLabels().stream()
					.filter(label -> query.isEmpty() || PinyinSearch.matches(query, label)).toList());
		}
		String action = raw.substring(0, firstSpace).trim();
		if (!List.of("标记", "快速到达", "查找", "隐藏标记", "设置", "gta", "默认", "ylgta", "yl默认").contains(action)) {
			return new Completion(firstSpace + 1, List.of());
		}
		if (List.of("gta", "默认", "ylgta", "yl默认").contains(action)) {
			return new Completion(firstSpace + 1, List.of());
		}
		String target = raw.substring(firstSpace + 1);
		if (action.equals("设置")) {
			// 设置子命令候选项:一级=设置项名,二级=该设置项的取值(开关=开/关,飞行模式=自动/三叉戟/烟花)
			// 保留末尾空格:输入「设置 选择飞行模式 」时就要列出取值,而不是等用户再敲一个字。
			String query = target.stripLeading();
			int leading = target.length() - query.length();
			int valueSplit = firstWhitespace(query);
			if (valueSplit < 0) {
				String partial = query.trim();
				List<String> options = List.of("选择飞行模式", "设置界面", "启用激流烟花", "到达后自动同意", "手握烟花/三叉戟时显示");
				return new Completion(firstSpace + 1 + leading, options.stream()
						.filter(o -> partial.isEmpty() || o.startsWith(partial) || PinyinSearch.matches(partial, o)).toList());
			}
			String option = query.substring(0, valueSplit).trim();
			String valuePart = query.substring(valueSplit + 1).trim();
			List<String> values = switch (option) {
				case "选择飞行模式" -> List.of("自动", "三叉戟", "烟花");
				case "启用激流烟花", "到达后自动同意", "手握烟花/三叉戟时显示" -> List.of("开", "关");
				default -> List.of();
			};
			return new Completion(firstSpace + 1 + leading + valueSplit + 1, values.stream()
					.filter(v -> valuePart.isEmpty() || v.startsWith(valuePart)
							|| PinyinSearch.matches(valuePart, v)).toList());
		}
		if (action.equals("快速到达")) {
			return completeQuickArrival(target, firstSpace + 1);
		}
		if (targets == null) {
			return new Completion(firstSpace + 1, List.of());
		}
		if (action.equals("隐藏标记")) {
			String query = target.trim();
			if (query.isEmpty()) {
				List<String> opts = new ArrayList<>();
				opts.add("全部");
				if (OledaFind.config() != null && OledaFind.config().hasTarget()) {
					opts.add("标记点·" + OledaFind.config().targetName);
				}
				return new Completion(firstSpace + 1, opts);
			}
			List<String> enabled = targets.enabledLeafSuggestions(config.enabledTypes, ConnectionLineRenderer.getMarkedTypeKey()).stream()
					.filter(label -> PinyinSearch.matches(query, label)).toList();
			return new Completion(firstSpace + 1, enabled);
		}
		return new Completion(firstSpace + 1 + targets.replacementStart(target), targets.suggestions(target));
	}

	/** /xfind 隐藏标记（无参数或"全部"）：隐藏当前所有开启的显示项，并取消已标记的追踪目标。 */
	private static int hideAll() {
		FindConfig config = OledaFind.config();
		// 标记目标持久化在 config 里,重启后 markedTypeKey 为 null,但路标点还在——无条件先清。
		boolean clearedMark = false;
		if (ConnectionLineRenderer.getMarkedTypeKey() != null) {
			ConnectionLineRenderer.cancelMark();
			clearedMark = true;
		}
		if (config.hasTarget()) {
			OledaFind.markers().clearTarget();
			clearedMark = true;
		}
		java.util.List<String> keys = new java.util.ArrayList<>(config.enabledTypes);
		for (String key : keys) {
			OledaFind.markers().setTypeEnabled(key, false, container(), playerX(), playerZ(), inNether());
		}
		if (keys.isEmpty() && !clearedMark) {
			msg("§7当前没有开启的显示项，也没有标记点");
			return 0;
		}
		msg("§7已隐藏全部显示项（" + keys.size() + " 项）" + (clearedMark ? "，已取消标记点" : ""));
		return 1;
	}

	/** 快速到达候选项:上下文(1/2/3/4、已标记)与分类选择器,全部标注 距离 + 模型ETA。 */
	private static Completion completeQuickArrival(String target, int argStart) {
		String query = target.trim();
		boolean ctxFresh = System.currentTimeMillis() - quickCtxAt < QUICK_CTX_TTL_MS && !quickCtx.isEmpty();
		// 数字输入且查找上下文新鲜 → 1/2/3/4 候选;其余(含空参)→ 分类选择器候选,全部标注 距离+ETA
		boolean digitQuery = !query.isEmpty() && query.charAt(0) >= '1' && query.charAt(0) <= '4';
		if (ctxFresh && (query.isEmpty() || digitQuery)) {
			// 查找上下文:1~4 号候选(带名称/距离/ETA 属性);空参时把正常筛选器候选接在同一列表后面
			List<String> labels = new java.util.ArrayList<>();
			for (int i = 0; i < Math.min(4, quickCtx.size()); i++) {
				if (!query.isEmpty() && !String.valueOf(i + 1).startsWith(query)) continue;
				QuickArrivalCandidate c = quickCtx.get(i);
				double d = Math.hypot(c.x() - playerX(), c.z() - playerZ());
				labels.add((i + 1) + "·" + c.name() + "·" + (int) d + "m·预计" + quickEtaText(d));
			}
			if (query.isEmpty()) {
				CommandTargets targets = targets();
				if (targets != null) {
					for (String label : targets.quickSuggestions("")) {
						labels.add(annotateQuick(label));
					}
				}
			}
			return new Completion(argStart, labels);
		}
		// 分类选择器:复用标记建议,逐项标注最近实例 距离/ETA(后台预计算缓存,主线程零扫描)
		CommandTargets targets = targets();
		if (targets == null) return new Completion(argStart, List.of());
		List<String> labels = new java.util.ArrayList<>();
		// 无上下文空参 → 与 标记 完全相同的分类候选树(结构/群系 → 细分 → 叶子)
		List<String> base = targets.quickSuggestions(target);
		for (String label : base) {
			labels.add(annotateQuick(label));
		}
		return new Completion(argStart + targets.replacementStart(target), labels);
	}

	/** 主线程只读缓存;未命中(预计算还没跑到)先踢一次后台重算,菜单永不卡顿。 */
	private static String annotateQuick(String label) {
		String cached = quickEtaCache.get(label);
		if (cached != null) return cached;
		refreshQuickAnnotations(playerX(), playerZ(), true);
		return label;
	}

	/** 客户端 tick 驱动:进世界即开始预计算,之后移动≥48格或≥15s才后台重算一轮。 */
	public static void tickQuickPrefetch(net.minecraft.client.Minecraft mc) {
		if (mc.player == null) return;
		refreshQuickAnnotations(mc.player.getX(), mc.player.getZ(), false);
	}

	/** 后台整表重算全部结构候选(分类+叶子)的距离/预计标注,算完原子替换缓存。 */
	private static void refreshQuickAnnotations(double px, double pz, boolean force) {
		if (quickPrefetchBusy.get()) return;
		long now = System.currentTimeMillis();
		double moved = Double.isNaN(prefetchLastX)
				? Double.MAX_VALUE
				: Math.hypot(px - prefetchLastX, pz - prefetchLastZ);
		if (!force && moved < 48 && now - prefetchLastAt < 15_000) return;
		if (!quickPrefetchBusy.compareAndSet(false, true)) return;
		final double fx = px;
		final double fz = pz;
		java.util.concurrent.CompletableFuture.runAsync(() -> {
			try {
				CommandTargets targets = targets();
				if (targets == null) return;
				java.util.Map<String, String> next = new java.util.HashMap<>();
				for (String label : targets.allStructureLabels()) {
					next.put(label, computeAnnotation(label, fx, fz));
				}
				quickEtaCache = java.util.Collections.unmodifiableMap(next);
				prefetchLastX = fx;
				prefetchLastZ = fz;
				prefetchLastAt = System.currentTimeMillis();
			} catch (RuntimeException ignored) {
				// 预计算失败不影响补全本体,下一轮 tick 重试
			} finally {
				quickPrefetchBusy.set(false);
			}
		});
	}

	/** 单个候选的标注:最近实例距离 + 两段模型ETA;非结构或无实例保持原样。 */
	private static String computeAnnotation(String label, double px, double pz) {
		try {
			CommandTargets targets = targets();
			if (targets == null || inNether()) return label;
			CommandTargets.Selection sel = targets.resolve(label);
			if (sel == null || sel.scope() != CommandTargets.Scope.STRUCTURE) return label;
			List<WorldgenData.StructRec> src = sel.leafId() == null
					? OledaFind.catalog().structuresOf(structureCategory(sel), OledaFind.data())
					: OledaFind.data().structuresOfId(sel.leafId());
			List<WorldgenData.StructRec> hits = FindResults.nearestStructures(src, px, pz, 1);
			if (hits.isEmpty()) return label;
			double d = Math.hypot(hits.get(0).x() - px, hits.get(0).z() - pz);
			// 后缀不含空格:整个候选是单个 token,tab 替换/再补全/执行解析都按整词处理。
			return label + "·" + (int) d + "m·预计" + quickEtaText(d);
		} catch (RuntimeException ignored) {
			return label;
		}
	}

	private static int firstWhitespace(String value) {
		for (int index = 0; index < value.length(); index++) {
			if (Character.isWhitespace(value.charAt(index))) return index;
		}
		return -1;
	}

	private static int commandCmd(CommandContext<FabricClientCommandSource> ctx) {
		String raw = StringArgumentType.getString(ctx, "command").trim();
		int split = firstWhitespace(raw);
		String action = split < 0 ? raw : raw.substring(0, split);
		String target = split < 0 ? "" : raw.substring(split + 1).trim();
        if (action.equals("重试")) return cn.oleda.find.onboarding.ClientAccess.retryInitialization();
		if ((action.equals("gta") || action.equals("默认") || action.equals("ylgta") || action.equals("yl默认"))
				&& target.isEmpty()) {
			msg("§e[欧乐达] Lite 只有 GTA 转场这一种飞行画面。");
			return 0;
		}
        if (!cn.oleda.find.onboarding.ClientAccess.ready()) return 0;
		if (!action.equals("设置") && !List.of("ylgta", "yl默认").contains(action)
				&& (OledaFind.data() == null || OledaFind.markers() == null)) {
			msg("§c[欧乐达] 结构索引还没有：它由服务器下发，连上欧乐达服务器并通过校验后会自动下载。"
					+ "离线时不影响本地飞行（Xaero 地图右键传送，或 /xtp x y z；校验卡住可输入 /xfind 重试）。");
			return 0;
		}
		return switch (action) {
		case "标记" -> markTarget(target);
		case "查找" -> findTarget(target);
		case "隐藏标记" -> (target.isEmpty() || target.equals("全部")) ? hideAll() : hideTarget(target);
		case "设置" -> settingsCmd(target);
		case "快速到达" -> quickArrival(target);
		default -> {
			if (action.isEmpty()) {
				msg("§e[欧乐达] /xfind 用法：标记 <名字>｜查找 <名字>｜快速到达 <名字>｜隐藏标记｜设置｜重试");
				msg("§7本地飞行：Xaero 地图右键传送，或 /xtp x y z。需要结构索引的命令要连上服务器并通过校验。");
				yield 1;
			}
			msg("§c未知选项，请使用：标记、快速到达、查找、隐藏标记、设置；扫描请用 F4（单击开关）");
			yield 0;
		}
		};
	}

	/** /xfind 快速到达 [分类 | 1/2/3/4]:结构点模式下单,复用标记选择器与 2 分钟查找/标记上下文。 */
	private static int quickArrival(String raw) {
		String t = raw.trim();
		boolean ctxFresh = System.currentTimeMillis() - quickCtxAt < QUICK_CTX_TTL_MS && !quickCtx.isEmpty();
		if (!t.isEmpty() && t.charAt(0) >= '1' && t.charAt(0) <= '4') {
			// 候选序号:仅限同一玩家在 /xfind 查找 或 裸 快速到达 列表后 2 分钟内使用
			if (!ctxFresh) {
				msg("§c候选 1/2/3/4 仅在 /xfind 标记/查找 后 2 分钟内可用");
				return 0;
			}
			int idx = t.charAt(0) - '1';
			if (idx >= quickCtx.size()) {
				msg("§c本次查找只有 " + quickCtx.size() + " 个候选");
				return 0;
			}
			return dispatchQuickArrival(quickCtx.get(idx));
		}
		if (t.isEmpty()) {
			// 标记/查找 建立的上下文 → 裸命令直接派遣第一候选；裸列表自身或无上下文 → 列出候选项
			if (ctxFresh && !"快速到达".equals(quickCtxSource)) {
				if (quickCtx.isEmpty()) {
					msg("§c结构点模式第一版仅支持结构目标（群系暂不支持）");
					return 0;
				}
				return dispatchQuickArrival(quickCtx.get(0));
			}
			msg("§e用法：/xfind 快速到达 <结构分类>；或先 /xfind 标记/查找，2 分钟内直接输入即可派遣（默认标记点/查找最近点）");
			return 0;
		}
		// 分类选择器:剥掉补全附带的 "·距离·预计" 后缀(标注无空格,整段后缀一次剥净)
		String selector = CommandTargets.stripQuickAnnotation(t);
		CommandTargets.Selection selection = targets().resolve(selector);
		if (selection == null) {
			msg("§c未找到唯一的中文群系或结构“" + selector + "”");
			return 0;
		}
		if (inNether()) {
			msg("§c结构点模式第一版仅支持主世界");
			return 0;
		}
		if (selection.scope() != CommandTargets.Scope.STRUCTURE) {
			msg("§c结构点模式第一版仅支持结构目标（群系暂不支持）");
			return 0;
		}
		List<WorldgenData.StructRec> source = selection.leafId() == null
				? OledaFind.catalog().structuresOf(structureCategory(selection), OledaFind.data())
				: OledaFind.data().structuresOfId(selection.leafId());
		List<WorldgenData.StructRec> hits = FindResults.nearestStructures(source, playerX(), playerZ(), 1);
		if (hits.isEmpty()) {
			msg("§c该分类附近没有已知实例");
			return 0;
		}
		WorldgenData.StructRec s0 = hits.get(0);
		return dispatchQuickArrival(new QuickArrivalCandidate(OledaFind.names().display(s0.id()), s0.x(), s0.y(), s0.z()));
	}

	private static int dispatchQuickArrival(QuickArrivalCandidate c) {
		if (inNether()) {
			msg("§c结构点模式第一版仅支持主世界");
			return 0;
		}
		double dist = Math.hypot(c.x() - playerX(), c.z() - playerZ());
		if (!FastArrivalClient.requestCommandStructureArrival(c.x(), c.y(), c.z())) return 0;
		recordQuickContext(List.of(c), "结构点");
		msg("§a[结构点模式] 已下单: " + c.name() + " @ " + c.x() + "," + c.z()
				+ " · 距离 " + (int) dist + "m · 预计" + quickEtaText(dist));
		return 1;
	}

	/**
	 * 预计耗时文本。这一单由本机飞时走整个 mod 共用的 ETA 模型(2026-12-05,与卡片同一个「谁来飞」判据、
	 * 同一套系数);bot 代飞 / 判不出谁来飞时仍是与服务端 /msg 预计同源的两段模型:>=250m 鞘翅(135m/s),否则地面(8m/s)。
	 */
	private static String quickEtaText(double dist) {
		double sec = quickEtaSeconds(dist);
		if (sec < 60) return String.format(Locale.ROOT, "%.0fs", sec);
		return String.format(Locale.ROOT, "%dm%02ds", (int) sec / 60, (int) sec % 60);
	}

	/** 250m 内按地面走;更远时本机飞就用统一模型(含起降与落地步行),否则沿用服务端的鞘翅口径。 */
	static double quickEtaSeconds(double dist) {
		if (dist < 250) return dist / 8.0;
		try {
			double local = cn.oleda.find.QuickEta.localSeconds(dist);
			if (local > 0) return local;
		} catch (Throwable ignored) {
			// 判不出这一单谁来飞:走服务端口径
		}
		return dist / 135.0;
	}

	private static void recordQuickContext(List<QuickArrivalCandidate> candidates, String source) {
		quickCtxAt = System.currentTimeMillis();
		quickCtxSource = source;
		quickCtx = candidates;
	}

	/** /xfind 设置：选择飞行模式 / 设置界面 / 启用激流烟花 / 到达后自动同意 / 手握烟花/三叉戟时显示。 */
	private static int settingsCmd(String raw) {
		FindConfig config = OledaFind.config();
		if (config == null) return 0;
		if (raw.startsWith("选曲") || raw.startsWith("phigros") || raw.startsWith("点位")) {
			msg("§e[欧乐达] Lite 没有点位选择界面：在 Xaero 地图上右键传送，或用 /xtp x y z。");
			return 0;
		}
		if (raw.startsWith("设置界面") || raw.startsWith("界面") || raw.startsWith("gui")) {
			msg("§e[欧乐达] Lite 没有设置界面，设置都用命令，见 /xfind 设置");
			return 1;
		}
		if (raw.startsWith("选择飞行模式") || raw.startsWith("飞行模式")) {
			String key = raw.startsWith("选择飞行模式") ? "选择飞行模式" : "飞行模式";
			String value = raw.substring(key.length()).trim();
			int mode = parseFlightMode(value);
			if (mode < 0) {
				msg("§e当前 选择飞行模式: " + SettingModes.flightModeLabel(SettingModes.flightMode(config))
						+ "（用法：/xfind 设置 选择飞行模式 自动|三叉戟|烟花）");
				return 1;
			}
			SettingModes.applyFlightMode(config, mode);
			config.save();
			OledaFind.onConfigChanged();
			msg("§a已设置 选择飞行模式: " + SettingModes.flightModeLabel(mode) + flightModeDetail(mode));
			return 1;
		}
		if (raw.startsWith("启用激流烟花") || raw.startsWith("激流烟花功能") || raw.startsWith("激流烟花")) {
			String key = raw.startsWith("启用激流烟花") ? "启用激流烟花"
					: raw.startsWith("激流烟花功能") ? "激流烟花功能" : "激流烟花";
			String value = raw.substring(key.length()).trim();
			Boolean on = parseToggle(value);
			if (on == null) {
				msg("§e当前 启用激流烟花: " + (config.riptideFireworkFeatureEnabled ? "开" : "关")
						+ "（用法：/xfind 设置 启用激流烟花 开|关）");
				return 1;
			}
			config.riptideFireworkFeatureEnabled = on;
			config.save();
			OledaFind.onConfigChanged();
			msg("§a已设置 启用激流烟花: " + (on ? "开" : "关")
					+ (on ? "，现在可以用 X 键切换激流烟花模式" : "，X 键已停用"));
			return 1;
		}
		if (raw.startsWith("到达后自动同意")) {
			String value = raw.substring("到达后自动同意".length()).trim();
			Boolean on = parseToggle(value);
			if (on == null) {
				msg("§e当前 到达后自动同意: " + (config.fastArrivalAutoAccept ? "开" : "关")
						+ "（用法：/xfind 设置 到达后自动同意 开|关）");
				return 1;
			}
			config.fastArrivalAutoAccept = on;
			config.save();
			OledaFind.onConfigChanged();
			msg("§a已设置 到达后自动同意: " + (config.fastArrivalAutoAccept ? "开" : "关"));
			return 1;
		}
		if (raw.startsWith("手握烟花/三叉戟时显示") || raw.startsWith("手握烟花") || raw.startsWith("三叉戟")) {
			// 短别名「手握烟花」「三叉戟」里没有「显示」两个字，按实际匹配到的那一个别名切。
			String key = raw.startsWith("手握烟花/三叉戟时显示") ? "手握烟花/三叉戟时显示"
					: raw.startsWith("手握烟花") ? "手握烟花" : "三叉戟";
			String value = raw.substring(key.length()).trim();
			Boolean on = parseToggle(value);
			if (on == null) {
				msg("§e当前 手握烟花/三叉戟时显示: " + (config.followProjectileTracking ? "开" : "关")
						+ "（用法：/xfind 设置 手握烟花/三叉戟时显示 开|关）");
				return 1;
			}
			config.followProjectileTracking = on;
			config.save();
			OledaFind.onConfigChanged();
			msg("§a已设置 手握烟花/三叉戟时显示: " + (config.followProjectileTracking ? "开" : "关"));
			return 1;
		}
		msg("§e设置用法：/xfind 设置 选择飞行模式 自动|三叉戟|烟花｜/xfind 设置 设置界面｜/xfind 设置 启用激流烟花 开|关｜/xfind 设置 到达后自动同意 开|关｜/xfind 设置 手握烟花/三叉戟时显示 开|关");
		return 1;
	}

	private static int parseFlightMode(String value) {
		if (value.equalsIgnoreCase("自动") || value.equalsIgnoreCase("auto")) return SettingModes.FLIGHT_AUTO;
		if (value.equalsIgnoreCase("三叉戟") || value.equalsIgnoreCase("trident")) return SettingModes.FLIGHT_TRIDENT;
		if (value.equalsIgnoreCase("烟花") || value.equalsIgnoreCase("firework") || value.equalsIgnoreCase("烟花飞行")) {
			return SettingModes.FLIGHT_FIREWORK;
		}
		return -1;
	}

	private static Boolean parseToggle(String value) {
		if (value.equalsIgnoreCase("开") || value.equalsIgnoreCase("on")) return Boolean.TRUE;
		if (value.equalsIgnoreCase("关") || value.equalsIgnoreCase("off")) return Boolean.FALSE;
		return null;
	}

	private static String flightModeDetail(int mode) {
		return switch (SettingModes.normalizeFlightMode(mode)) {
			case SettingModes.FLIGHT_TRIDENT -> "（本地飞行只走激流三叉戟）";
			case SettingModes.FLIGHT_FIREWORK -> "（本地飞行只走鞘翅烟花）";
			default -> "（三叉戟与烟花自动二选一，三叉戟优先）";
		};
	}

	static String formatListEntry(boolean enabled, String displayName, int count) {
		return (enabled ? "[✓] " : "[ ] ") + displayName + " x" + count;
	}

	static String suggestionLabel(String id, StructureNames names) {
		return names.display(id);
	}

	static String targetWaypointId(int index, int x, int z) {
		return "target#" + index + "@" + x + "," + z;
	}

	private static int hideTarget(String raw) {
		if (raw.startsWith("标记点")) {
			if (!OledaFind.config().hasTarget()) {
				msg("§c当前没有标记点");
				return 0;
			}
			ConnectionLineRenderer.cancelMark();
			OledaFind.markers().clearTarget();
			msg("§7已取消标记点: " + OledaFind.config().targetName);
			return 1;
		}
		CommandTargets.Selection selection = targets().resolve(raw);
		String key = visibleTypeKey(selection);
		if (key == null) {
			msg("§c“" + raw + "”不是最终群系或结构，请选择一个中文细分项");
			return 0;
		}
		String markedKey = ConnectionLineRenderer.getMarkedTypeKey();
		FindConfig cfg = OledaFind.config();
		boolean markedThis = (markedKey != null && markedKey.equals(key))
				|| (cfg.hasTarget() && key.equals(cfg.targetTypeKey));
		if (markedThis) {
			ConnectionLineRenderer.cancelMark();
			OledaFind.markers().clearTarget();
			msg("§7已取消标记: " + selectionName(selection));
			return 1;
		}
		if (!typeVisible(OledaFind.config().enabledTypes, selection)) {
			msg("§c“" + selectionName(selection) + "”当前未开启显示，无法隐藏");
			return 0;
		}
		OledaFind.markers().setTypeEnabled(key, false, container(), playerX(), playerZ(), inNether());
		msg("§7已隐藏: " + selectionName(selection));
		return 1;
	}

	/** 扫描数量解析：缺省 4；1~20 有效（超出钳到 20）；非法输入返回 -1。 */
	static int scanLimit(String raw) {
		String s = raw == null ? "" : raw.trim();
		if (s.isEmpty()) return 4;
		if (!s.matches("\\d{1,9}")) return -1;
		int n = Integer.parseInt(s);
		if (n < 1) return -1;
		return Math.min(n, 20);
	}

	/** 快捷键共用：触发一次单次扫描（结果线约 5 秒渐隐）。 */
	public static void triggerScanOnce() {
		if (OledaFind.data() == null || OledaFind.markers() == null) return;
		doScan(true, true);
	}

	/** 快捷键共用：清除当前目标标点与追踪线。 */
	public static void clearTargetAction() {
		ConnectionLineRenderer.clearMarks();
		if (OledaFind.markers() != null) OledaFind.markers().clearTarget();
	}

    /** Do not replay scan presses made while preparation or welcome owns the entry points. */
    public static void discardLockedScanInput() {
        var key = FindKeyMappings.REALTIME_SCAN;
        if (key != null) while (key.consumeClick()) { }
        if (scanActive) {
            scanActive = false;
            lastScanKeys.clear();
            ConnectionLineRenderer.clearLiveScanPoints();
            if (OledaFind.markers() != null) OledaFind.markers().clearLiveScan();
        }
    }

	public static void tickScan(Minecraft mc) {
		// 语义(2026-09-16 用户改版):F4 = 实时扫描**开关**,按一下开、再按一下关。
		// 原来是「按住 ` 才扫」;` 已经改作 Phigros 快捷面板的手势键。
		// 每 tick 无条件 consumeClick —— 界面开着的时候按的 F4 也算数,不能漏。
		var key = FindKeyMappings.REALTIME_SCAN;
		if (key != null && key.consumeClick()) {
			scanToggle = !scanToggle;
			cn.oleda.find.OverlayNotice.actionBar("§f已切换 F4 实时扫描 为 "
					+ (scanToggle ? "§a开启" : "§c关闭"));
		}

		// 整页界面开着时暂停(沿用旧条件 mc.gui.screen() == null)。
		// **快捷面板不停**:它走 HUD 覆盖层,不设 mc.gui.screen(),所以扫描照常跑。
		boolean want = scanToggle && mc.gui.screen() == null && mc.player != null && mc.level != null;
		if (!want) {
			if (scanActive) {
				scanActive = false;
				lastScanKeys.clear();
				ConnectionLineRenderer.clearLiveScanPoints();
				OledaFind.markers().clearLiveScan();
			}
			return;
		}
		if (!scanActive) {
			scanActive = true; scanCooldown = 0; lastScanX = mc.player.getX(); lastScanZ = mc.player.getZ();
			doScan(true, false);
			return;
		}
		if (++scanCooldown < 5) return;
		if (Math.hypot(mc.player.getX() - lastScanX, mc.player.getZ() - lastScanZ) < 2.0) return;
		scanCooldown = 0; lastScanX = mc.player.getX(); lastScanZ = mc.player.getZ(); doScan(false, false);
	}

	/** F4 扫描开关的持久状态（跨 tick）。关掉时下面那段清理逻辑照旧跑一次。 */
	private static boolean scanToggle;

	private static void doScan(boolean isFirst, boolean oneShot) {
		boolean neth = inNether();
		double px = playerX(), pz = playerZ();
		java.util.Map<String, String> cur = new java.util.LinkedHashMap<>();
		java.util.List<Vec3> linePoints = new java.util.ArrayList<>();
		java.util.List<TemporaryScanState.Point> markerPoints = new java.util.ArrayList<>();
		if (neth) {
			var data = OledaFind.data();
			java.util.Map<String, double[]> bd = new java.util.LinkedHashMap<>();
			for (int r = 64; r <= 1280 && bd.size() < 4; r += 64) {
				for (int a = 0; a < 16; a++) {
					int sx = (int)(px + r * Math.cos(a * Math.PI / 8));
					int sz = (int)(pz + r * Math.sin(a * Math.PI / 8));
					String b = data.netherBiomeAt(sx, sz);
					if (b == null) continue;
					double d = Math.hypot(sx - px, sz - pz);
					if (!bd.containsKey(b) || d < bd.get(b)[0]) bd.put(b, new double[]{d, sx, sz});
				}
			}
			int rk = 1;
			for (var e : bd.entrySet()) { if (rk > 4) break;
				int x = (int) e.getValue()[1], z = (int) e.getValue()[2];
				linePoints.add(new Vec3(x, 64, z));
				markerPoints.add(new TemporaryScanState.Point("scan:biome:" + e.getKey() + "@" + x + "," + z,
						x, 64, z, OledaFind.biomes().display(e.getKey()), OledaFind.biomes().markerInitial(e.getKey())));
				cur.put(e.getKey(), "§b" + rk + ". " + OledaFind.biomes().display(e.getKey()) + " §7@ " + x + "," + z + " (" + (int)e.getValue()[0] + "m)"); rk++; }
		} else {
			var hits = FindResults.nearestStructures(nearbyStructures(px, pz), px, pz, 4);
			int rk = 1;
			for (var s : hits) { linePoints.add(new Vec3(s.x(), s.y(), s.z())); String k = s.id() + "@" + s.x() + "," + s.z();
				markerPoints.add(new TemporaryScanState.Point("scan:structure:" + k, s.x(), s.y(), s.z(),
						OledaFind.names().display(s.id()), OledaFind.names().markerInitial(s.id())));
				cur.put(k, "§e" + rk + ". " + OledaFind.names().display(s.id()) + " §7@ " + s.x() + "," + s.z() + " (" + (int)Math.round(Math.sqrt(dist2(s,px,pz))) + "m)"); rk++; }
		}
		if (oneShot) {
			// 单次扫描：结果线走临时线通道（默认 5 秒、末秒渐隐后自动消失）
			ConnectionLineRenderer.showTemporary(linePoints);
			OledaFind.markers().showTemporaryScan(markerPoints, container());
			if (cur.isEmpty()) msg("§7本次扫描没有发现附近目标");
			for (String l : cur.values()) msg(l);
			return;
		}
		ConnectionLineRenderer.setLiveScanPoints(linePoints);
		OledaFind.markers().showLiveScan(markerPoints, container());
		if (isFirst) {
			if (cur.isEmpty()) msg("§7本次扫描没有发现附近目标");
			for (String l : cur.values()) msg(l);
		} else {
			var add = cur.keySet().stream().filter(k -> !lastScanKeys.contains(k)).toList();
			var rem = lastScanKeys.stream().filter(k -> !cur.containsKey(k)).toList();
			if (add.isEmpty() && rem.isEmpty()) return;
			for (String k : rem) msg("§7← " + k.replaceAll("@.*", ""));
			for (String k : add) msg("§a→ " + cur.get(k));
		}
		lastScanKeys.clear(); lastScanKeys.addAll(cur.keySet());
	}

	/**
	 * 半径预过滤：实时/单次扫描只关心身边目标，避免对全量结构排序造成卡顿。
	 * 先问坐标网格要圆所在格子里的下标（升序，结果顺序与全表过一遍逐项相同）；
	 * 网格还没建好时 WorldgenData 给 null，这一次照旧全表过。
	 */
	private static List<WorldgenData.StructRec> nearbyStructures(double px, double pz) {
		double r2 = SCAN_RADIUS * SCAN_RADIUS;
		WorldgenData data = OledaFind.data();
		List<WorldgenData.StructRec> all = data.allStructures();
		int[] candidates = data.structureIndicesNear(px, pz, SCAN_RADIUS);
		List<WorldgenData.StructRec> out = new ArrayList<>();
		if (candidates == null) {
			for (WorldgenData.StructRec s : all) {
				double dx = s.x() - px, dz = s.z() - pz;
				if (dx * dx + dz * dz <= r2) out.add(s);
			}
			return out;
		}
		for (int index : candidates) {
			WorldgenData.StructRec s = all.get(index);
			double dx = s.x() - px, dz = s.z() - pz;
			if (dx * dx + dz * dz <= r2) out.add(s);
		}
		return out;
	}

	static String visibleTypeKey(CommandTargets.Selection selection) {
		if (selection == null || selection.leafId() == null) return null;
		return selection.scope().label + "|" + selection.leafId();
	}

	/**
	 * 隐藏守卫：与显示渲染（{@link FindConfig#isTypeEnabled}）、隐藏补全
	 * （{@link CommandTargets#enabledLeafSuggestions}）保持同一套双格式容忍——
	 * 当前版本写入 {@code 结构|id / 群系|id} 前缀键，旧版 settings.json 存裸 id。
	 * 前缀键优先判定，避免「群系|id」让同名结构误通过；裸 id 兼容历史数据，
	 * 隐藏成功后会经 setTypeEnabled(false) 一并清除，settings.json 自愈为前缀格式。
	 */
	static boolean typeVisible(Set<String> enabledTypes, CommandTargets.Selection selection) {
		if (selection == null || selection.leafId() == null) return false;
		return enabledTypes.contains(visibleTypeKey(selection)) || enabledTypes.contains(selection.leafId());
	}

	private static String selectionName(CommandTargets.Selection selection) {
		StructureNames dictionary = selection.scope() == CommandTargets.Scope.STRUCTURE ? OledaFind.names() : OledaFind.biomes();
		return dictionary.display(selection.leafId());
	}

	private static int findTarget(String raw) {
		CommandTargets.Selection selection = targets().resolve(raw);
		if (selection == null) {
			msg("§c未找到唯一的中文群系或结构“" + raw + "”");
			return 0;
		}
		if (!supportedInDimension(selection.scope(), inNether())) {
			msg("§c地狱仅支持群系查找，不支持结构查找");
			return 0;
		}
		if (selection.scope() == CommandTargets.Scope.BIOME) {
			return selection.leafId() == null ? findNearestBiome(selection.category().leafIds()) : findNearestBiome(selection.leafId());
		}
		return showNearest(structureCategory(selection), selection.leafId());
	}

	private static int showNearest(StructureCatalog.Category category, String subtype) {
		WorldgenData data = OledaFind.data();
		StructureNames names = OledaFind.names();
		List<WorldgenData.StructRec> source = subtype == null ? OledaFind.catalog().structuresOf(category, data) : data.structuresOfId(subtype);
		List<WorldgenData.StructRec> hits = FindResults.nearestStructures(source, playerX(), playerZ(), 4);
		if (!hits.isEmpty()) {
			ConnectionLineRenderer.showTemporary(hits.stream().map(s -> new Vec3(s.x(), s.y(), s.z())).toList());
		}
		String label = subtype == null ? category.displayName() : names.display(subtype);
		double px = playerX(), pz = playerZ();
		StringBuilder sb = new StringBuilder("§e最近 " + hits.size() + " 个 " + label + "：");
		for (int i = 0; i < hits.size(); i++) {
			WorldgenData.StructRec s = hits.get(i);
			int d = (int) Math.round(Math.sqrt(dist2(s, px, pz)));
			sb.append("\n").append(i + 1).append(". ").append(names.display(s.id())).append(" @ ")
					.append(s.x()).append(", ").append(s.z()).append("  (§7距离 ")
					.append(d).append("m§r)");
		}
		msg(sb.toString());
		recordQuickContext(hits.stream()
				.map(t -> new QuickArrivalCandidate(names.display(t.id()), t.x(), t.y(), t.z())).toList(), "查找");
		return 1;
	}

	private static int markTarget(String raw) {
		// 支持 "选择器 数量":一次标注最近 N 个点(N=2-9;缺省 1)
		String selector = raw.trim();
		int count = 1;
		int sp = selector.lastIndexOf(' ');
		if (sp > 0) {
			String tail = selector.substring(sp + 1).trim();
			if (tail.matches("[2-9]")) {
				count = Integer.parseInt(tail);
				selector = selector.substring(0, sp).trim();
			}
		}
		CommandTargets.Selection selection = targets().resolve(selector);
		if (selection == null) {
			msg("§c未找到唯一的中文群系或结构“" + selector + "”");
			return 0;
		}
		if (!supportedInDimension(selection.scope(), inNether())) {
			msg("§c地狱仅支持群系标记，不支持结构标记");
			return 0;
		}
		if (selection.scope() == CommandTargets.Scope.BIOME) {
			return selection.leafId() == null ? markNearestBiome(selection.category().leafIds()) : markNearestBiome(selection.leafId());
		}
		return count > 1
				? markNearestMultiple(structureCategory(selection), selection.leafId(), count)
				: markNearest(structureCategory(selection), selection.leafId(), 0);
	}

	/** 一次性标注最近 N 个实例:独立路标桶 + 临时连线 + 全部进快速到达上下文(1/2/3... 派遣)。 */
	private static int markNearestMultiple(StructureCatalog.Category category, String subtype, int count) {
		WorldgenData data = OledaFind.data();
		StructureNames names = OledaFind.names();
		List<WorldgenData.StructRec> source = subtype == null
				? OledaFind.catalog().structuresOf(category, data)
				: data.structuresOfId(subtype);
		List<WorldgenData.StructRec> hits = FindResults.nearestStructures(source, playerX(), playerZ(), count);
		if (hits.isEmpty()) {
			msg("§c该分类附近没有可标注结果");
			return 0;
		}
		var container = container();
		OledaFind.markers().setMultiMarks(hits,
				i -> (i + 1) + ". " + names.display(hits.get(i).id()) + " @ " + hits.get(i).x() + "," + hits.get(i).z(),
				container);
		WorldgenData.StructRec first = hits.get(0);
		OledaFind.markers().setTarget(first.x(), first.y(), first.z(), names.display(first.id()),
				targetWaypointId(0, first.x(), first.z()), "结构|" + first.id(), container);
		ConnectionLineRenderer.showTemporary(hits.stream().map(s -> new Vec3(s.x(), s.y(), s.z())).toList());
		recordQuickContext(hits.stream()
				.map(t -> new QuickArrivalCandidate(names.display(t.id()), t.x(), t.y(), t.z())).toList(), "标记");
		StringBuilder sb = new StringBuilder("§a已标注 " + hits.size() + " 个点（1/2/3… 可直接快速到达）：");
		for (int i = 0; i < hits.size(); i++) {
			WorldgenData.StructRec s = hits.get(i);
			int d = (int) Math.round(Math.sqrt(dist2(s, playerX(), playerZ())));
			sb.append("\n").append(i + 1).append(". ").append(names.display(s.id())).append(" @ ")
					.append(s.x()).append(", ").append(s.z()).append("  (§7").append(d).append("m§r)");
		}
		msg(sb.toString());
		return 1;
	}

	private static CommandTargets targets() {
		return CommandTargets.build(OledaFind.data(), OledaFind.catalog(), OledaFind.names(), OledaFind.biomes());
	}

	private static StructureCatalog.Category structureCategory(CommandTargets.Selection selection) {
		return new StructureCatalog.Category(selection.category().label(), selection.category().leafIds(), List.of());
	}

	private static int markNearest(StructureCatalog.Category category, String subtype, int index) {
		List<WorldgenData.StructRec> source = subtype == null
				? OledaFind.catalog().structuresOf(category, OledaFind.data())
				: OledaFind.data().structuresOfId(subtype);
		List<WorldgenData.StructRec> hits = FindResults.nearestStructures(source, playerX(), playerZ(), 1);
		if (index >= hits.size()) {
			msg("§c该查询只有 " + hits.size() + " 个可标记结果");
			return 0;
		}
		WorldgenData.StructRec s = hits.get(index);
		var container = container();
		String label = OledaFind.names().display(s.id());
		OledaFind.markers().setTarget(s.x(), s.y(), s.z(), label, targetWaypointId(index, s.x(), s.z()), "结构|" + s.id(), container);
		ConnectionLineRenderer.markTyped(s.x(), s.y(), s.z(), "结构|" + s.id());
		recordQuickContext(List.of(new QuickArrivalCandidate(label, s.x(), s.y(), s.z())), "标记");
		msg("§a已添加标点: " + label + " @ " + s.x() + ", " + s.z() + "（2 分钟内可 /xfind 快速到达 直接派遣）");
		return 1;
	}

	static String biomeResultText(int x, int z, String displayName, boolean nether) {
		return "§e(" + x + ", " + z + ") 群系: §a" + displayName + "§r" + (nether ? " §7[地狱]" : "");
	}

	private static boolean inNether() {
		Player p = Minecraft.getInstance().player;
		return p != null && p.level() != null && p.level().dimension().toString().contains("the_nether");
	}

	static boolean supportedInDimension(CommandTargets.Scope scope, boolean inNether) {
		return !inNether || scope == CommandTargets.Scope.BIOME;
	}

	private static int findNearestBiome(String biome) {
		return showNearestBiomes(OledaFind.biomes().display(biome), List.of(biome));
	}

	private static int findNearestBiome(List<String> biomes) {
		return showNearestBiomes("该群系分类", biomes);
	}

	private static int showNearestBiomes(String label, List<String> biomes) {
		recordQuickContext(List.of(), "群系"); // 结构点模式第一版仅支持结构目标,群系操作使结构上下文失效
		int x = (int) Math.round(playerX());
		int z = (int) Math.round(playerZ());
		List<WorldgenData.BiomeRec> hits = FindResults.nearestBiomes(OledaFind.data(), biomes, x, z, inNether(), 4);
		if (!hits.isEmpty()) {
			ConnectionLineRenderer.showTemporary(hits.stream().map(b -> new Vec3(b.x(), 64.0, b.z())).toList());
		}
		if (hits.isEmpty()) {
			msg("§c离线索引中没有“" + label + "”的可用群系点");
			return 0;
		}
		StringBuilder sb = new StringBuilder("§e最近 " + hits.size() + " 个 " + label + "：");
		for (int i = 0; i < hits.size(); i++) {
			WorldgenData.BiomeRec hit = hits.get(i);
			int distance = (int) Math.round(Math.hypot(hit.x() - x, hit.z() - z));
			sb.append("\n").append(i + 1).append(". ").append(OledaFind.biomes().display(hit.id()))
					.append(" @ ").append(hit.x()).append(", ").append(hit.z())
					.append("  (§7距离 ").append(distance).append("m§r)");
		}
		msg(sb.toString());
		return 1;
	}

	private static int markNearestBiome(String biome) {
		int x = (int) Math.round(playerX());
		int z = (int) Math.round(playerZ());
		WorldgenData.BiomeRec hit = OledaFind.data().nearestBiome(biome, x, z, inNether());
		if (hit == null) {
			msg("§c无法添加群系标点：索引没有对应结果");
			return 0;
		}
		String label = OledaFind.biomes().display(biome);
		OledaFind.markers().setTarget(hit.x(), 64, hit.z(), label, targetWaypointId(0, hit.x(), hit.z()), "群系|" + hit.id(), container());
		ConnectionLineRenderer.markTyped(hit.x(), 64, hit.z(), "群系|" + hit.id());
		msg("§a已添加群系标点: " + label + " @ " + hit.x() + ", " + hit.z());
		return 1;
	}

	/** 群系分类（多个叶子）取最近一个打标。 */
	private static int markNearestBiome(List<String> biomes) {
		recordQuickContext(List.of(), "群系");
		int x = (int) Math.round(playerX());
		int z = (int) Math.round(playerZ());
		WorldgenData.BiomeRec hit = OledaFind.data().nearestBiome(biomes, x, z, inNether());
		if (hit == null) {
			msg("§c无法添加群系标点：索引没有对应结果");
			return 0;
		}
		String label = OledaFind.biomes().display(hit.id());
		OledaFind.markers().setTarget(hit.x(), 64, hit.z(), label, targetWaypointId(0, hit.x(), hit.z()), "群系|" + hit.id(), container());
		ConnectionLineRenderer.markTyped(hit.x(), 64, hit.z(), "群系|" + hit.id());
		msg("§a已添加群系标点: " + label + " @ " + hit.x() + ", " + hit.z());
		return 1;
	}

	private static double dist2(WorldgenData.StructRec s, double px, double pz) {
		double dx = s.x() - px, dz = s.z() - pz;
		return dx * dx + dz * dz;
	}

	private static double playerX() {
		Player p = Minecraft.getInstance().player;
		return p == null ? 0 : p.getX();
	}

	private static double playerZ() {
		Player p = Minecraft.getInstance().player;
		return p == null ? 0 : p.getZ();
	}

	private static xaero.hud.minimap.world.container.MinimapWorldContainer container() {
		return OledaFind.currentContainer();
	}

	private static void msg(String text) {
		Player p = Minecraft.getInstance().player;
		if (p != null) {
			Minecraft.getInstance().gui.hud.getChat().addClientSystemMessage(cn.oleda.find.HudText.component(Component.literal(text)));
		} else {
			Minecraft.getInstance().gui.hud.getChat().addClientSystemMessage(cn.oleda.find.HudText.component(Component.literal(text)));
		}
	}
}
