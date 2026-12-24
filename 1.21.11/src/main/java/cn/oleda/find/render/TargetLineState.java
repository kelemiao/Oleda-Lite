package cn.oleda.find.render;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

import net.minecraft.world.phys.Vec3;

/**
 * 目标连线状态（纯逻辑，可单测）。
 *
 * <p>持久标记线来自「标记」命令：新标记替换旧线，「清除全部目标标点」时清空；
 * 临时结果线来自「查找」/「扫描」：默认 5 秒过期，最后 1 秒线性渐隐。
 */
public final class TargetLineState {

	public record RenderPoint(Vec3 pos, float alpha, boolean persistent) {}

	public record TempPoint(Vec3 pos, long expireAtMs, long durationMs) {}

	private final List<Vec3> marks = new ArrayList<>();
	private String markedTypeKey;
	private final List<TempPoint> temporaries = new ArrayList<>();
	private List<Vec3> livePoints = List.of();
	private final LongSupplier clock;
	/** 每次改动 +1;渲染端拿它判断上一次算好的点表还能不能用(见 {@link #activePoints})。 */
	private int version;
	private int cachedVersion = -1;
	private long cachedAt;
	private long cachedFadeFrom;
	private List<RenderPoint> cached = List.of();

	public TargetLineState(LongSupplier clock) {
		this.clock = clock;
	}

	/** 设置（替换）持久标记线。 */
	public void setMark(Vec3 pos) {
		setMark(pos, null);
	}

	public void setMark(Vec3 pos, String typeKey) {
		marks.clear();
		marks.add(pos);
		markedTypeKey = typeKey;
		version++;
	}

	public boolean consumeMarkWithin(double radiusBlocks, Vec3 playerPos) {
		if (marks.isEmpty()) {
			return false;
		}
		for (Vec3 m : marks) {
			if (m.distanceTo(playerPos) <= radiusBlocks) {
				marks.clear();
				markedTypeKey = null;
				version++;
				return true;
			}
		}
		return false;
	}

	public void clearMarks() {
		markedTypeKey = null;
		marks.clear();
		version++;
	}

	public void addTemporary(List<Vec3> points, long durationMs) {
		long now = clock.getAsLong();
		for (Vec3 p : points) {
			temporaries.add(new TempPoint(p, now + durationMs, durationMs));
		}
		version++;
	}

	public void setLivePoints(List<Vec3> points) {
		livePoints = points == null || points.isEmpty() ? List.of() : List.copyOf(points);
		version++;
	}

	public void clearLivePoints() {
		livePoints = List.of();
		version++;
	}

	public String getMarkedTypeKey() {
		return markedTypeKey;
	}

	public void purgeExpired() {
		long now = clock.getAsLong();
		if (temporaries.removeIf(t -> now >= t.expireAtMs())) version++;
	}

	/**
	 * 清理过期项后返回当前应渲染的点（临时线含渐隐 alpha）。
	 *
	 * <p>渲染每帧都会来问。状态没变、而且临时线都还没进入最后一秒渐隐时(那时 alpha 恒为 1),
	 * 直接返回上一次算好的那张表:内容与重新逐个构造的完全相同,只是不再每帧建一遍对象。
	 */
	public List<RenderPoint> activePoints() {
		purgeExpired();
		long now = clock.getAsLong();
		int built = version;
		if (built == cachedVersion && now >= cachedAt && now < cachedFadeFrom) return cached;
		List<RenderPoint> out = new ArrayList<>(marks.size() + temporaries.size() + livePoints.size());
		for (Vec3 m : marks) {
			out.add(new RenderPoint(m, 1.0f, true));
		}
		long fadeFrom = Long.MAX_VALUE;
		for (TempPoint t : temporaries) {
			float remain = (t.expireAtMs() - now) / 1000.0f;
			float alpha = Math.max(0.0f, Math.min(1.0f, remain));
			out.add(new RenderPoint(t.pos(), alpha, false));
			fadeFrom = Math.min(fadeFrom, t.expireAtMs() - 1000L);
		}
		for (Vec3 p : livePoints) out.add(new RenderPoint(p, 1.0f, false));
		cachedVersion = built;
		cachedAt = now;
		cachedFadeFrom = fadeFrom;
		return cached = out;
	}
}
