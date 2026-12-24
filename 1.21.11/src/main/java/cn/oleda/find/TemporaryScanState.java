package cn.oleda.find;

import java.util.List;
import java.util.function.LongSupplier;

/** Transient scan results shared by the line renderer and Xaero marker bridge. */
public final class TemporaryScanState {

	public record Point(String id, int x, int y, int z, String name, String initial) {}

	private final LongSupplier clock;
	private List<Point> points = List.of();
	private long expiresAtMs = Long.MIN_VALUE;

	public TemporaryScanState(LongSupplier clock) {
		this.clock = clock;
	}

	public void showTemporary(List<Point> points, long durationMs) {
		this.points = points == null ? List.of() : List.copyOf(points);
		expiresAtMs = clock.getAsLong() + durationMs;
	}

	public void showLive(List<Point> points) {
		this.points = points == null ? List.of() : List.copyOf(points);
		expiresAtMs = Long.MAX_VALUE;
	}

	public boolean expireIfNeeded() {
		return expiresAtMs != Long.MAX_VALUE && clock.getAsLong() >= expiresAtMs && clear();
	}

	public boolean clear() {
		boolean changed = !points.isEmpty();
		points = List.of();
		expiresAtMs = Long.MIN_VALUE;
		return changed;
	}

	public List<Point> points() {
		return points;
	}
}
