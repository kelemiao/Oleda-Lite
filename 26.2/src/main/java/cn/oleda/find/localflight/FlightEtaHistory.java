package cn.oleda.find.localflight;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 本机飞行历史 —— ETA 校准的数据源（2026-12-05 主人：「根据客户端历史飞行记录（同款调参前提下）
 * 优化一下整个 mod 所有 ETA 的算法」）。
 *
 * <p>每趟<b>到达</b>的自动飞行落一笔：巡航均速（按巡航里程加权）与各固定段耗时
 * （起飞前 / 爬升 / 逼近 / 降落 / 落地步行），按「<b>服务器 + 飞行模式 + 调参签名</b>」分档保存到
 * {@code config/oleda/flight-eta-history.json}。换了调参就是另一档，互不污染；同一档里旧样本
 * 逐趟衰减，服务器状态变了也会跟上。
 *
 * <p>取值顺序（{@link #coefficients}）：本档历史 → 同模式的旧遥测先验 → 内置兜底。
 * 旧遥测（{@code flight-telemetry.jsonl}，升级前就在攒）没有调参签名，所以只导入一次、
 * 单独存成「legacy」档，仅在本档还没有样本时兜着 —— 升级后的第一趟就比原来的常数准。
 *
 * <p>红线：历史只服务展示，绝不能影响飞行 —— 读取在后台线程，写入异步，任何异常一律吞掉。
 * 合并 / 取档的算术是纯函数（{@link FlightEtaModel#merge}、{@link #resolve}），单测直接喂。
 */
public final class FlightEtaHistory {

	/**
	 * 一趟到达航班的实测样本（秒 / 格）；{@code -1} = 这趟没有这一段。
	 *
	 * @param cruiseM 巡航段推进的水平距离
	 * @param cruiseEndM 巡航结束时到目标的水平剩余距离
	 */
	public record Sample(double preFlightS, double ascendS, double cruiseS, double approachS,
			double descendS, double walkS, double cruiseM, double cruiseEndM) {
		/** 这趟巡航段的均速（m/s）；样本不足返回 -1（短途的巡航段被起速拉低，没有代表性）。 */
		public double cruiseMps() {
			return cruiseM >= 300 && cruiseS >= 2 ? cruiseM / cruiseS : -1;
		}
	}

	/** 旧遥测里的一条到达航班（纯数据，便于单测）。 */
	record LegacyFlight(boolean riptide, double dist, JsonObject phaseS) {
		Sample sample() {
			return new Sample(-1, sec("ascend"), sec("cruise"), sec("approach"), sec("descend"),
					sec("walk_to_target"),
					sec("cruise") >= 2 ? Math.max(0, dist - LEGACY_NON_CRUISE_M) : -1, -1);
		}

		private double sec(String key) {
			return number(phaseS, key, -1);
		}
	}

	private static final String FILE_NAME = "flight-eta-history.json";
	private static final String TELEMETRY_NAME = "flight-telemetry.jsonl";
	private static final int VERSION = 1;
	/** 旧遥测每个模式最多导入多少趟（只取最近的）。 */
	private static final int MAX_LEGACY_FLIGHTS = 40;
	/** 旧遥测的起降 / 逼近 / 步行在巡航之外顺带推进的水平距离估计（格）。 */
	private static final double LEGACY_NON_CRUISE_M = 80.0;

	/** 不可变快照；主线程读，更新时整体替换。 */
	private static volatile Map<String, FlightEtaModel.Coefficients> profiles = Map.of();
	private static volatile boolean loaded;
	private static boolean loading;
	private static volatile boolean legacyImported;
	private static final List<Pending> PENDING = new ArrayList<>();
	private static final Object LOCK = new Object();

	/** 读取在后台线程完成之前攒下的样本，读完再并进去。 */
	private record Pending(boolean riptide, FlightParams par, String server, Sample sample) {
	}

	private FlightEtaHistory() {
	}

	/** 当前这一档（服务器 + 模式 + 调参）的系数：历史 → 同模式旧遥测 → 兜底。 */
	public static FlightEtaModel.Coefficients coefficients(boolean riptide) {
		FlightEtaModel.Coefficients fallback = FlightEtaModel.fallback(FlightParams.current(), riptide);
		if (!inGame()) return fallback;          // 没有游戏实例（单测 / 工具）：不碰文件，不起线程
		ensureLoaded();
		return resolve(profiles, tuningKey(FlightParams.current(), riptide, serverId()),
				legacyKey(riptide), fallback);
	}

	/** 一趟到达了：把实测样本并进当前档。读取还没完成就先攒着，读完再并。 */
	public static void recordArrival(boolean riptide, Sample sample) {
		if (sample == null || !inGame()) return;
		FlightParams par = FlightParams.current();
		String server = serverId();
		synchronized (LOCK) {
			if (!loaded) {
				PENDING.add(new Pending(riptide, par, server, sample));
			} else {
				profiles = updated(profiles, riptide, par, server, sample);
				saveAsync();
			}
		}
		ensureLoaded();
	}

	// ───────────────────────── 分档 ─────────────────────────

	/** 历史分档的键：服务器 + 飞行模式 + 调参签名。 */
	public static String tuningKey(FlightParams par, boolean riptide, String serverId) {
		return (serverId == null ? "" : serverId) + "|" + (riptide ? "riptide" : "firework")
				+ "|" + paramsSignature(par);
	}

	/** 旧遥测导入档的键（没有调参签名，按模式各一条）。 */
	public static String legacyKey(boolean riptide) {
		return "legacy|" + (riptide ? "riptide" : "firework");
	}

	private static FlightParams signed;
	private static String signature = "";

	/**
	 * 调参签名：调参表全部数值字段（按字段名排序）的稳定哈希 —— 「同款调参」的判据。
	 * 同一个调参对象只算一次（每帧都会问）。
	 */
	public static String paramsSignature(FlightParams par) {
		FlightParams p = par == null ? FlightParams.defaults() : par;
		synchronized (FlightEtaHistory.class) {
			if (p == signed) return signature;
			List<String> names = new ArrayList<>();
			Map<String, Double> values = new HashMap<>();
			for (java.lang.reflect.Field field : p.getClass().getFields()) {
				Class<?> type = field.getType();
				if (type != double.class && type != int.class) continue;
				try {
					names.add(field.getName());
					values.put(field.getName(), ((Number) field.get(p)).doubleValue());
				} catch (IllegalAccessException ignored) {
					// public 字段不会走到这里
				}
			}
			Collections.sort(names);
			StringBuilder sb = new StringBuilder();
			for (String name : names) {
				sb.append(name).append('=').append(values.get(name)).append(';');
			}
			signature = Integer.toHexString(sb.toString().hashCode());
			signed = p;
			return signature;
		}
	}

	// ───────────────────────── 纯函数（单测直接喂） ─────────────────────────

	/**
	 * 取档：本档有样本用本档；否则用同模式的旧遥测先验；都没有就只剩兜底
	 * （本档存在但还没样本时，它的 -1 字段同样由兜底补齐）。
	 */
	static FlightEtaModel.Coefficients resolve(Map<String, FlightEtaModel.Coefficients> all,
			String key, String legacyKey, FlightEtaModel.Coefficients fallback) {
		FlightEtaModel.Coefficients exact = all.get(key);
		if (exact != null && exact.measured()) return FlightEtaModel.resolve(exact, fallback);
		FlightEtaModel.Coefficients legacy = all.get(legacyKey);
		if (legacy != null && legacy.measured()) return FlightEtaModel.resolve(legacy, fallback);
		return FlightEtaModel.resolve(exact, fallback);
	}

	/**
	 * 并入一趟样本。本档还是空白时，拿同模式的旧遥测先验打底（耗时照搬、可信度打折），
	 * 这样升级后的头一两趟不会因为「只有一个样本」反而比先验更飘。
	 */
	static Map<String, FlightEtaModel.Coefficients> updated(Map<String, FlightEtaModel.Coefficients> all,
			boolean riptide, FlightParams par, String server, Sample sample) {
		String key = tuningKey(par, riptide, server);
		FlightEtaModel.Coefficients base = all.get(key);
		if (base == null || !base.measured()) {
			FlightEtaModel.Coefficients legacy = all.get(legacyKey(riptide));
			if (legacy != null && legacy.measured()) base = FlightEtaModel.scale(legacy, 0.35);
		}
		Map<String, FlightEtaModel.Coefficients> copy = new HashMap<>(all);
		copy.put(key, FlightEtaModel.merge(base, sample));
		return Map.copyOf(copy);
	}

	/**
	 * 旧遥测里攒下的到达航班：按模式各并成一条先验。
	 * 列表顺序 = 时间顺序（越靠后权重越大，见 {@link FlightEtaModel#merge} 的衰减）。
	 */
	static Map<String, FlightEtaModel.Coefficients> foldLegacy(List<LegacyFlight> flights,
			Map<String, FlightEtaModel.Coefficients> into) {
		Map<String, FlightEtaModel.Coefficients> out = new HashMap<>(into);
		Map<Boolean, FlightEtaModel.Coefficients> folded = new HashMap<>();
		for (LegacyFlight flight : flights) {
			folded.put(flight.riptide(), FlightEtaModel.merge(folded.get(flight.riptide()), flight.sample()));
		}
		for (var e : folded.entrySet()) {
			String key = legacyKey(e.getKey());
			FlightEtaModel.Coefficients existing = out.get(key);
			if (existing == null || !existing.measured()) out.put(key, e.getValue());
		}
		return Map.copyOf(out);
	}

	// ───────────────────────── 读写 ─────────────────────────

	private static void ensureLoaded() {
		synchronized (LOCK) {
			if (loaded || loading) return;
			loading = true;
		}
		Thread thread = new Thread(FlightEtaHistory::load, "Oleda-FlightEtaHistory");
		thread.setDaemon(true);
		thread.start();
	}

	private static void load() {
		Loaded start = new Loaded(Map.of(), false);
		try {
			start = loadDir(dir());
		} catch (Throwable ignored) {
			// 连游戏目录都拿不到：这一趟先用兜底，下一次到达会重新写一份好的
		}
		boolean imported = start.imported();
		Map<String, FlightEtaModel.Coefficients> read = start.profiles();
		boolean drained = false;
		synchronized (LOCK) {
			if (imported) legacyImported = true;
			profiles = read;
			loaded = true;
			loading = false;
			while (!PENDING.isEmpty()) {
				Pending pending = PENDING.remove(0);
				profiles = updated(profiles, pending.riptide(), pending.par(), pending.server(),
						pending.sample());
				drained = true;
			}
		}
		if (imported || drained) saveAsync();
	}

	/** 一个目录里读出来的起始档，以及这次是否新导入了旧遥测（要写回文件）。 */
	record Loaded(Map<String, FlightEtaModel.Coefficients> profiles, boolean imported) {
	}

	/**
	 * 读一个目录：先读历史文件，没见过「已导入」标记就把旧遥测并进来。
	 * 历史文件不存在（升级后第一次运行）或读坏了都不影响导入 —— 读取和导入各自兜底，
	 * 不会因为前者抛异常把后者整段跳过（2026-12-06 修：首趟因此用不上校准值）。
	 */
	static Loaded loadDir(Path dir) {
		JsonObject root = readHistory(dir);
		Map<String, FlightEtaModel.Coefficients> read = parseProfiles(root);
		if (root != null && flag(root, "legacyImported")) return new Loaded(read, false);
		return new Loaded(importTelemetry(dir, read), true);
	}

	/** 历史文件的内容；文件不存在、读不动、不是 JSON 对象都给 null。 */
	private static JsonObject readHistory(Path dir) {
		try {
			Path file = dir.resolve(FILE_NAME);
			return Files.isRegularFile(file)
					? parse(Files.readString(file, StandardCharsets.UTF_8)) : null;
		} catch (Throwable t) {
			return null;
		}
	}

	private static Map<String, FlightEtaModel.Coefficients> parseProfiles(JsonObject root) {
		if (root == null || !root.has("profiles") || !root.get("profiles").isJsonObject()) return Map.of();
		Map<String, FlightEtaModel.Coefficients> out = new HashMap<>();
		for (var e : root.getAsJsonObject("profiles").entrySet()) {
			if (!e.getValue().isJsonObject()) continue;
			try {
				JsonObject o = e.getValue().getAsJsonObject();
				out.put(e.getKey(), FlightEtaModel.sanitize(new FlightEtaModel.Coefficients(
						num(o, "cruiseMps", 0), num(o, "cruiseWeight", 0), num(o, "preFlightS", -1),
						num(o, "ascendS", -1), num(o, "approachS", -1), num(o, "descendS", -1),
						num(o, "walkS", -1), num(o, "cruiseEndM", -1), (int) num(o, "flights", 0))));
			} catch (Throwable ignored) {
				// 坏条目跳过
			}
		}
		return Map.copyOf(out);
	}

	/** 读旧遥测（.{@code jsonl} 与轮转出来的 {@code .1}），每个模式只留最近 {@value #MAX_LEGACY_FLIGHTS} 趟。 */
	private static Map<String, FlightEtaModel.Coefficients> importTelemetry(Path dir,
			Map<String, FlightEtaModel.Coefficients> into) {
		Map<Boolean, ArrayDeque<LegacyFlight>> kept = new HashMap<>();
		for (String name : new String[]{TELEMETRY_NAME + ".1", TELEMETRY_NAME}) {
			Path file = dir.resolve(name);
			if (!Files.isRegularFile(file)) continue;
			Map<String, Boolean> modes = new HashMap<>();   // 航班 id → 模式
			try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				String line;
				while ((line = reader.readLine()) != null) {
					JsonObject row = parse(line);
					if (row == null) continue;
					String id = str(row, "f");
					if ("flight_start".equals(str(row, "ev"))) {
						if (!id.isEmpty()) modes.put(id, "riptide".equals(str(row, "mode")));
					} else if ("flight_end".equals(str(row, "ev"))) {
						Boolean riptide = modes.remove(id);
						JsonElement phases = row.get("phase_s");
						// 只收「到达」的自动航班：中止 / 应急的各段耗时没有代表性
						if (riptide == null || !str(row, "outcome").startsWith("ARRIVED")
								|| phases == null || !phases.isJsonObject()) continue;
						double dist = num(row, "dist", 0);
						if (dist < 500) continue;
						ArrayDeque<LegacyFlight> queue = kept.computeIfAbsent(riptide, k -> new ArrayDeque<>());
						queue.addLast(new LegacyFlight(riptide, dist, phases.getAsJsonObject()));
						if (queue.size() > MAX_LEGACY_FLIGHTS) queue.removeFirst();
					}
				}
			} catch (Throwable ignored) {
				// 这一个文件读不动就跳过
			}
		}
		List<LegacyFlight> flights = new ArrayList<>();
		flights.addAll(kept.getOrDefault(true, new ArrayDeque<>()));
		flights.addAll(kept.getOrDefault(false, new ArrayDeque<>()));
		return foldLegacy(flights, into);
	}

	private static JsonObject toJson(Map<String, FlightEtaModel.Coefficients> all) {
		JsonObject root = new JsonObject();
		root.addProperty("version", VERSION);
		root.addProperty("legacyImported", legacyImported);
		JsonObject profilesJson = new JsonObject();
		for (var e : all.entrySet()) {
			FlightEtaModel.Coefficients c = e.getValue();
			JsonObject o = new JsonObject();
			o.addProperty("cruiseMps", c.cruiseMps());
			o.addProperty("cruiseWeight", c.cruiseWeight());
			o.addProperty("preFlightS", c.preFlightS());
			o.addProperty("ascendS", c.ascendS());
			o.addProperty("approachS", c.approachS());
			o.addProperty("descendS", c.descendS());
			o.addProperty("walkS", c.walkS());
			o.addProperty("cruiseEndM", c.cruiseEndM());
			o.addProperty("flights", c.flights());
			profilesJson.add(e.getKey(), o);
		}
		root.add("profiles", profilesJson);
		return root;
	}

	private static void saveAsync() {
		JsonObject snapshot = toJson(profiles);
		Thread thread = new Thread(() -> save(snapshot), "Oleda-FlightEtaHistory-Save");
		thread.setDaemon(true);
		thread.start();
	}

	private static void save(JsonObject root) {
		try {
			Path file = dir().resolve(FILE_NAME);
			Files.createDirectories(file.getParent());
			Path temp = file.resolveSibling(FILE_NAME + ".tmp");
			Files.writeString(temp, root.toString(), StandardCharsets.UTF_8);
			try {
				Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (Throwable ignored) {
				Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (Throwable ignored) {
			// 红线：历史写不进去不影响任何事，下次再写
		}
	}

	private static Path dir() {
		return FabricLoader.getInstance().getConfigDir().resolve("oleda");
	}

	/** 游戏实例在不在（在才读写本机文件；单测 / 离线工具里一律走兜底）。 */
	private static boolean inGame() {
		try {
			return net.minecraft.client.Minecraft.getInstance() != null;
		} catch (Throwable t) {
			return false;
		}
	}

	/** 当前服务器（分档键的一部分）；拿不到给空串。 */
	static String serverId() {
		try {
			net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
			if (mc == null) return "";
			var server = mc.getCurrentServer();
			if (server != null) return String.valueOf(server.ip);
			return mc.hasSingleplayerServer() ? "singleplayer" : "";
		} catch (Throwable t) {
			return "";
		}
	}

	private static JsonObject parse(String text) {
		if (text == null || text.isBlank()) return null;
		try {
			JsonElement element = JsonParser.parseString(text);
			return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
		} catch (Throwable t) {
			return null;
		}
	}

	private static double num(JsonObject o, String key, double fallback) {
		return number(o, key, fallback);
	}

	private static double number(JsonObject o, String key, double fallback) {
		JsonElement e = o == null ? null : o.get(key);
		if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return fallback;
		double v = e.getAsDouble();
		return Double.isFinite(v) ? v : fallback;
	}

	private static boolean flag(JsonObject o, String key) {
		JsonElement e = o.get(key);
		return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
	}

	private static String str(JsonObject o, String key) {
		JsonElement e = o.get(key);
		return e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString() ? "" : e.getAsString();
	}
}
