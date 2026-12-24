package cn.oleda.find.render;

import java.util.List;

import cn.oleda.find.FindConfig;
import cn.oleda.find.TrackingItemGate;
import cn.oleda.find.OledaFind;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.phys.Vec3;

/**
 * 使用 Olela-tools 同一类渲染时机与准星起点；目标状态仍由 FinderLite 自己维护。
 */
public final class ConnectionLineRenderer {

	private static final TargetLineState STATE = new TargetLineState(System::currentTimeMillis);
	private static final int MARK_RGB = 0xFF7828;
	private static final int TEMP_RGB = 0x3CC8FF;

	public static void register() {
		WorldRenderEvents.BEFORE_DEBUG_RENDER.register(context -> {
			FindConfig config = OledaFind.config();   // 这一帧只读一次配置
			if (!shouldRender(config)) return;
			var points = getPoints(config);
			if (points.isEmpty()) return;

			Minecraft mc = Minecraft.getInstance();
			var camera = mc.gameRenderer.getMainCamera();
			Vec3 cameraPosition = camera.position();
			var forward = camera.forwardVector();
			Vec3 crosshairStart = OledaTracerGeometry.crosshairStart(cameraPosition,
					new Vec3(forward.x(), forward.y(), forward.z()));
			MultiBufferSource provider = context.consumers();
			if (provider == null) return;
			float lineWidth = config == null ? 2.0f : config.lineWidth;
			int maxTemporaryLines = config == null ? 8 : config.maxTemporaryLines;

			int tempCount = 0;
			for (var p : points) {
				boolean isTemp = !p.persistent();
				if (isTemp && tempCount >= maxTemporaryLines) continue;
				if (isTemp) tempCount++;

				int rgb = p.persistent() ? MARK_RGB : TEMP_RGB;
				int r=(rgb>>16)&0xFF, g=(rgb>>8)&0xFF, b=rgb&0xFF;
				int a = Math.max(28, (int)(p.alpha() * 255));

				OledaTracerRenderer.line(provider, context.matrices().last().pose(), cameraPosition,
						crosshairStart, p.pos(), r, g, b, a, lineWidth);
			}
		});
	}

	private static boolean shouldRender(FindConfig config) {
		if (config != null && !config.showConnectionLines) return false;
		Minecraft mc = Minecraft.getInstance();
		return mc.player != null && mc.level != null;
	}

	private static List<TargetLineState.RenderPoint> getPoints(FindConfig config) {
		if (config != null && config.followProjectileTracking
				&& !TrackingItemGate.shouldTrack(true,
					Minecraft.getInstance().player.getMainHandItem(),
					Minecraft.getInstance().player.getOffhandItem())) return List.of();
		STATE.purgeExpired();
		return STATE.activePoints();
	}

	public static void mark(double x, double y, double z) { STATE.setMark(new Vec3(x, y, z), null); }
	public static void markTyped(double x, double y, double z, String typeKey) { STATE.setMark(new Vec3(x, y, z), typeKey); }
	public static void clearMarks() { STATE.clearMarks(); }
	public static void cancelMark() { STATE.clearMarks(); }
	public static String getMarkedTypeKey() { return STATE.getMarkedTypeKey(); }
	public static boolean hasMark() { return STATE.getMarkedTypeKey() != null; }

	public static void showTemporary(List<Vec3> points) {
		if (points != null && !points.isEmpty()) {
			long d = OledaFind.config() == null ? 5000L : OledaFind.config().temporaryLineDurationMs;
			STATE.addTemporary(points, d);
		}
	}
	public static void setLiveScanPoints(List<Vec3> pts) { STATE.setLivePoints(pts); }
	public static void clearLiveScanPoints() { STATE.clearLivePoints(); }
	public static boolean consumeArrivalWithin(double r, Vec3 p) { return STATE.consumeMarkWithin(r, p); }
}
