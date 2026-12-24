package cn.oleda.find;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.resources.Identifier;

import xaero.common.minimap.waypoints.Waypoint;
import xaero.hud.minimap.waypoint.WaypointColor;
import xaero.hud.minimap.waypoint.WaypointPurpose;
import xaero.hud.minimap.waypoint.thirdparty.ThirdPartyWaypointManager;
import xaero.hud.minimap.waypoint.thirdparty.ThirdPartyWaypoints;
import xaero.hud.minimap.world.container.MinimapWorldContainer;

/**
 * 标点服务：把离线索引里的结构，经 Xaero 官方第三方标点通道
 * （ThirdPartyWaypointManager → 每个结构集一个 origin 桶）注入地图渲染。
 *
 * <p>每个桶自带 enabled 状态（"常显开关"），桶内标点只选择玩家附近若干
 * （maxPerType / maxRadius 限制），避免几十万标点拖垮渲染。
 */
public final class MarkerService {

	public static final String ORIGIN_NS = "oleda";
	/** 目标（查找结果）专用桶。 */
	public static final String TARGET_ORIGIN_PATH = "target";
	public static final String MULTI_MARK_ORIGIN_PATH = "multi_mark";
	/** Transient results from one-shot and held-key scans. */
	public static final String SCAN_ORIGIN_PATH = "scan";

	private final WorldgenData data;
	private final FindConfig config;
	private final StructureNames structureNames;
	private final StructureNames biomeNames;
	private final Map<String, ThirdPartyWaypoints> buckets = new HashMap<>();
	private double lastPlayerX = Double.NaN;
	private double lastPlayerZ = Double.NaN;
	private MinimapWorldContainer lastContainer;
	private MinimapWorldContainer targetContainer;
	private volatile ThirdPartyWaypoints targetBucket;
	private volatile ThirdPartyWaypoints multiMarkBucket;
	private volatile MinimapWorldContainer multiMarkContainer;
	private MinimapWorldContainer scanContainer;
	private volatile ThirdPartyWaypoints scanBucket;
	private final TemporaryScanState scanState = new TemporaryScanState(System::currentTimeMillis);

	public MarkerService(WorldgenData data, FindConfig config, StructureNames structureNames, StructureNames biomeNames) {
		this.data = data;
		this.config = config;
		this.structureNames = structureNames;
		this.biomeNames = biomeNames;
	}

	/** 玩家移动距离是否足够触发重刷。 */
	public boolean shouldRefresh(double px, double pz) {
		if (Double.isNaN(lastPlayerX)) {
			return true;
		}
		double dx = px - lastPlayerX, dz = pz - lastPlayerZ;
		return dx * dx + dz * dz >= (double) config.refreshDistance * config.refreshDistance;
	}

	/**
	 * 按当前过滤器与玩家位置重刷全部桶（旧桶清空后重建）。
	 * 调用方保证 container 非空。
	 */
	public void refresh(MinimapWorldContainer container, double px, double pz) {
		refresh(container, px, pz, false);
	}

	public void refresh(MinimapWorldContainer container, double px, double pz, boolean inNether) {
		lastContainer = container;
		lastPlayerX = px;
		lastPlayerZ = pz;
		for (ThirdPartyWaypoints b : buckets.values()) {
			b.clear();
		}
		buckets.clear();
		if (!config.masterOn) {
			return;
		}
		ThirdPartyWaypointManager mgr = container.getThirdPartyWaypointManager();
		long budget = 6000; // 单次刷新最多新增的标点数量，防卡死
		for (String typeKey : List.copyOf(config.enabledTypes)) {
			if (budget <= 0) {
				break;
			}
			boolean biome = typeKey.startsWith("群系|");
			if (!supportedInDimension(typeKey, inNether)) continue;
			String typeId = typeKey.startsWith("结构|") || biome ? typeKey.substring(3) : typeKey;
			if (biome) {
				WorldgenData.BiomeRec hit = data.nearestBiome(typeId, (int) Math.round(px), (int) Math.round(pz), inNether);
				if (hit == null) continue;
				ThirdPartyWaypoints bucket = mgr.get(Identifier.fromNamespaceAndPath(ORIGIN_NS, sanitize(typeKey)));
				bucket.clear();
				bucket.setEnabledStateGetter(() -> config.isTypeEnabled(typeKey));
				String displayName = biomeNames.display(typeId);
				Waypoint waypoint = new Waypoint(hit.x(), 64, hit.z(),
						displayName + " (" + hit.x() + ", " + hit.z() + ")",
						biomeNames.markerInitial(typeId), colorFor(typeKey), WaypointPurpose.NORMAL, false, true);
				try {
					bucket.add(typeId + "@" + hit.x() + "," + hit.z(), waypoint);
					budget--;
				} catch (RuntimeException ignored) {
					// 单个群系标点异常不影响其他常显项。
				}
				buckets.put(typeKey, bucket);
				continue;
			}
			List<WorldgenData.StructRec> all = data.structuresOfId(typeId);
			if (all.isEmpty()) {
				continue;
			}
			List<WorldgenData.StructRec> chosen = pick(all, px, pz);
			int take = Math.min(chosen.size(), config.maxPerType);
			ThirdPartyWaypoints bucket = mgr.get(Identifier.fromNamespaceAndPath(ORIGIN_NS, sanitize(typeKey)));
			bucket.clear();
			bucket.setEnabledStateGetter(() -> config.isTypeEnabled(typeKey));
			WaypointColor color = colorFor(typeId);
			String displayName = structureNames.display(typeId);
			String markerInitial = structureNames.markerInitial(typeId);
			for (int i = 0; i < take && budget > 0; i++) {
				WorldgenData.StructRec s = chosen.get(i);
				String id = s.id() + "@" + s.x() + "," + s.z();
				Waypoint wp = new Waypoint(s.x(), s.y(), s.z(),
						displayName + " (" + s.x() + ", " + s.z() + ")",
						markerInitial,
						color,
						WaypointPurpose.NORMAL,
						false, true);
				try {
					bucket.add(id, wp);
					budget--;
				} catch (RuntimeException ignored) {
					// 同名/异常跳过单个标点
				}
			}
			buckets.put(typeKey, bucket);
		}
	}

	static boolean supportedInDimension(String typeKey, boolean inNether) {
		return !inNether || typeKey.startsWith("群系|");
	}

	/** 勾选/取消一个类型后立即生效。 */
	public void setTypeEnabled(String typeKey, boolean enabled, MinimapWorldContainer container, double px, double pz, boolean inNether) {
		updateEnabledTypes(config.enabledTypes, typeKey, enabled);
		config.save();
		if (container != null) {
			refresh(container, px, pz, inNether);
		}
	}

	static void updateEnabledTypes(Set<String> enabledTypes, String typeKey, boolean enabled) {
		// 对称清理旧版裸 id 遗留：结构| 与 群系| 都要把裸 id 一并移除，否则旧 settings.json
		// 里隐藏群系后重启会因裸 id 残留而重新显示。
		if (typeKey.startsWith("结构|")) enabledTypes.remove(typeKey.substring(3));
		if (typeKey.startsWith("群系|")) enabledTypes.remove(typeKey.substring(3));
		if (enabled) enabledTypes.add(typeKey);
		else enabledTypes.remove(typeKey);
	}

	/** 主开关。 */
	public void setMasterOn(boolean on, MinimapWorldContainer container, double px, double pz) {
		config.masterOn = on;
		config.save();
		if (container != null) {
			refresh(container, px, pz);
		}
	}

	/** 目标标点（/xfind goto 结果）。 */
	public void setTarget(int x, int y, int z, String name, String waypointId, MinimapWorldContainer container) {
		setTarget(x, y, z, name, waypointId, null, container);
	}

	public void setTarget(int x, int y, int z, String name, String waypointId, String typeKey, MinimapWorldContainer container) {
		String dimension = OledaFind.currentDimension();
		config.setTarget(x, y, z, name, waypointId, typeKey, dimension);
		config.save();
        cn.oleda.find.render.ConnectionLineRenderer.markTyped(x, y, z,
                typeKey == null || typeKey.isBlank() ? "target" : typeKey);
        if (container != null) {
            try { attachTarget(container, dimension); }
            catch (LinkageError error) { cn.oleda.find.compat.XaeroCompatibility.disableWaypoints(error); }
            catch (RuntimeException ignored) { /* Xaero may still be changing worlds. */ }
        }
	}

	/** Re-attaches the persisted destination after Xaero creates a new world container. */
	public void ensureTargetAttached(MinimapWorldContainer container, String dimension) {
		if (container != null && config.hasTarget()
				&& targetBucket != null && targetContainer == container && targetBucket.getCount() > 0) {
			return;
		}
		if (container != null && config.hasTarget()) {
			attachTarget(container, dimension);
		}
	}

	private void attachTarget(MinimapWorldContainer container, String dimension) {
		if (!config.targetDimension.isBlank() && dimension != null && !config.targetDimension.equals(dimension)) {
			return;
		}
        if (targetBucket != null && targetContainer != container) targetBucket.clear();
		ThirdPartyWaypointManager mgr = container.getThirdPartyWaypointManager();
		ThirdPartyWaypoints bucket = mgr.get(Identifier.fromNamespaceAndPath(ORIGIN_NS, TARGET_ORIGIN_PATH));
		bucket.clear();
		bucket.setEnabledStateGetter(() -> config.masterOn);
		Waypoint wp = new Waypoint(config.targetX, config.targetY, config.targetZ, config.targetName,
				"T", WaypointColor.RED, WaypointPurpose.DESTINATION, false, true);
		bucket.add(config.targetWaypointId, wp);
		targetBucket = bucket;
		targetContainer = container;
		lastContainer = container;
	}

	/** 一次性标注多个点:独立桶存放 N 个编号路标,随 clearTarget 一并清除。 */
	public void setMultiMarks(java.util.List<WorldgenData.StructRec> hits, java.util.function.IntFunction<String> labelOf,
			MinimapWorldContainer container) {
        if (container == null) return;
		ThirdPartyWaypointManager mgr = container.getThirdPartyWaypointManager();
		ThirdPartyWaypoints bucket = mgr.get(Identifier.fromNamespaceAndPath(ORIGIN_NS, MULTI_MARK_ORIGIN_PATH));
		bucket.clear();
		bucket.setEnabledStateGetter(() -> config.masterOn);
		for (int i = 0; i < hits.size(); i++) {
			WorldgenData.StructRec s = hits.get(i);
			bucket.add("multi_" + i + "_" + s.x() + "_" + s.z(),
					new Waypoint(s.x(), s.y(), s.z(), labelOf.apply(i),
							String.valueOf((char) ('1' + Math.min(i, 8))), WaypointColor.RED,
							WaypointPurpose.NORMAL, false, true));
		}
		multiMarkBucket = bucket;
		multiMarkContainer = container;
	}

	public void clearMultiMarks() {
		if (multiMarkBucket != null) {
			multiMarkBucket.clear();
			multiMarkBucket = null;
		}
	}

	public void clearTarget() {
        cn.oleda.find.render.ConnectionLineRenderer.clearMarks();
		clearMultiMarks();
		if (targetBucket != null) {
			targetBucket.clear();
			targetBucket = null;
		}
		targetContainer = null;
		config.clearTarget();
		config.save();
	}

    public void tickTracking(String dimension, net.minecraft.world.phys.Vec3 player) {
        tickTemporaryScans(null);
        boolean sameDimension = config.targetDimension.isBlank() || config.targetDimension.equals(dimension);
        if (!sameDimension) {
            cn.oleda.find.render.ConnectionLineRenderer.clearMarks();
            return;
        }
        if (config.hasTarget() && !cn.oleda.find.render.ConnectionLineRenderer.hasMark()) {
            cn.oleda.find.render.ConnectionLineRenderer.markTyped(config.targetX, config.targetY, config.targetZ,
                    config.targetTypeKey.isBlank() ? "target" : config.targetTypeKey);
        }
        if (cn.oleda.find.render.ConnectionLineRenderer.consumeArrivalWithin(10, player)) {
            clearTarget();
        }
    }

	/** Shows one scan result set until the configured temporary-line duration elapses. */
	public void showTemporaryScan(List<TemporaryScanState.Point> points, MinimapWorldContainer container) {
		scanState.showTemporary(points, config.temporaryLineDurationMs);
		attachScan(container);
	}

	/** Replaces the visible scan result set while the realtime-scan key is held. */
	public void showLiveScan(List<TemporaryScanState.Point> points, MinimapWorldContainer container) {
		scanState.showLive(points);
		attachScan(container);
	}

	/** Clears realtime scan results immediately when its key is released. */
	public void clearLiveScan() {
		scanState.clear();
		clearScanBucket();
	}

	/** Keeps the temporary Xaero bucket aligned with the matching temporary line lifecycle. */
	public void tickTemporaryScans(MinimapWorldContainer container) {
		if (scanState.expireIfNeeded()) {
			clearScanBucket();
			return;
		}
		if (!scanState.points().isEmpty() && scanContainer != container) {
			attachScan(container);
		}
	}

	private void attachScan(MinimapWorldContainer container) {
		if (container == null) return;
		ThirdPartyWaypoints bucket = container.getThirdPartyWaypointManager()
				.get(Identifier.fromNamespaceAndPath(ORIGIN_NS, SCAN_ORIGIN_PATH));
		bucket.clear();
		bucket.setEnabledStateGetter(() -> config.masterOn);
		for (TemporaryScanState.Point point : scanState.points()) {
			Waypoint waypoint = new Waypoint(point.x(), point.y(), point.z(),
					point.name() + " (" + point.x() + ", " + point.z() + ")", point.initial(),
					colorFor(point.id()), WaypointPurpose.NORMAL, false, true);
			bucket.add(point.id(), waypoint);
		}
		scanBucket = bucket;
		scanContainer = container;
	}

	private void clearScanBucket() {
		if (scanBucket != null) scanBucket.clear();
		scanBucket = null;
		scanContainer = null;
	}

	public int targetCount() {
		return targetBucket == null ? 0 : targetBucket.getCount();
	}

	public List<ThirdPartyWaypoints> allBuckets() {
		List<ThirdPartyWaypoints> out = new ArrayList<>(buckets.values());
		if (targetBucket != null) {
			out.add(targetBucket);
		}
		if (scanBucket != null) {
			out.add(scanBucket);
		}
		return out;
	}

	public MinimapWorldContainer lastContainer() {
		return lastContainer;
	}

	/** 按到 (px,pz) 的距离取最近的一批（只取前 maxPerType 名）。 */
	private List<WorldgenData.StructRec> pick(List<WorldgenData.StructRec> all, double px, double pz) {
		List<WorldgenData.StructRec> list = new ArrayList<>(all);
		double r2 = (double) config.maxRadius * config.maxRadius;
		list.removeIf(s -> {
			double dx = s.x() - px, dz = s.z() - pz;
			return dx * dx + dz * dz > r2;
		});
		list.sort(Comparator.comparingDouble(s -> {
			double dx = s.x() - px, dz = s.z() - pz;
			return dx * dx + dz * dz;
		}));
		return list;
	}

	static String sanitize(String typeKey) {
		String prefix = "";
		String rest = typeKey;
		if (rest.startsWith("结构|")) {
			prefix = "s/";
			rest = rest.substring(3);
		} else if (rest.startsWith("群系|")) {
			prefix = "b/";
			rest = rest.substring(3);
		}
		StringBuilder sb = new StringBuilder(prefix);
		for (int i = 0; i < rest.length(); i++) {
			char c = rest.charAt(i);
			if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '/' || c == '.' || c == '_' || c == '-') {
				sb.append(c);
			} else if (c == ':') {
				sb.append('_');
			} else {
				sb.append(String.format("_u%04x", (int) c));
			}
		}
		return sb.toString();
	}

	private static WaypointColor colorFor(String set) {
		return WaypointColor.values()[Math.floorMod(set.hashCode(), WaypointColor.values().length)];
	}
}
