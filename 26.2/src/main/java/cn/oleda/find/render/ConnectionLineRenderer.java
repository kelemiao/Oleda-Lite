package cn.oleda.find.render;

import java.util.List;
import cn.oleda.find.FindConfig;
import cn.oleda.find.TrackingItemGate;
import cn.oleda.find.OledaFind;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

/** 世界空间追踪线渲染。目标状态和扫描调用由命令层维护。 */
public final class ConnectionLineRenderer {
    private static final TargetLineState STATE = new TargetLineState(System::currentTimeMillis);
    private static final int MARK_RGB = 0xFF7828;
    private static final int TEMP_RGB = 0x3CC8FF;

    private ConnectionLineRenderer() {}

    public static void register() {
		LevelRenderEvents.BEFORE_GIZMOS.register(ConnectionLineRenderer::renderWorld);
    }

    private static void renderWorld(LevelRenderContext context) {
        FindConfig config = OledaFind.config();   // 这一帧只读一次配置
        if (!shouldRender(config)) return;
        List<TargetLineState.RenderPoint> points = getPoints(config);
        if (points.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
		var camera = mc.gameRenderer.mainCamera();
		Vec3 cameraPosition = camera.position();
		var forward = camera.forwardVector();
		Vec3 crosshairStart = OledaTracerGeometry.crosshairStart(cameraPosition,
				new Vec3(forward.x(), forward.y(), forward.z()));
        var collector = context.submitNodeCollector();
        var poseStack = context.poseStack();
        float lineWidth = config == null ? 2.0f : config.lineWidth;
        int maxTemporaryLines = config == null ? 8 : config.maxTemporaryLines;
        collector.submitCustomGeometry(poseStack, OledaRenderLayers.ESP_LINES, (pose, buffer) -> {
            int tempCount = 0;
            for (TargetLineState.RenderPoint point : points) {
                boolean temporary = !point.persistent();
                if (temporary && tempCount >= maxTemporaryLines) continue;
                if (temporary) tempCount++;
                int rgb = point.persistent() ? MARK_RGB : TEMP_RGB;
                int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
                int a = Math.max(28, (int) (point.alpha() * 255.0f));
                OledaTracerRenderer.line(buffer, pose, cameraPosition, crosshairStart, point.pos(),
                        r, g, b, a, lineWidth);
            }
        });
    }

    private static boolean shouldRender(FindConfig config) {
        if (config != null && !config.showConnectionLines) return false;
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && mc.level != null;
    }

    private static List<TargetLineState.RenderPoint> getPoints(FindConfig config) {
        Minecraft mc = Minecraft.getInstance();
        if (config != null && config.followProjectileTracking && !TrackingItemGate.shouldTrack(true,
                mc.player.getMainHandItem(), mc.player.getOffhandItem())) return List.of();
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
            long duration = OledaFind.config() == null ? 5_000L : OledaFind.config().temporaryLineDurationMs;
            STATE.addTemporary(points, duration);
        }
    }
    public static void setLiveScanPoints(List<Vec3> points) { STATE.setLivePoints(points); }
    public static void clearLiveScanPoints() { STATE.clearLivePoints(); }
    public static boolean consumeArrivalWithin(double radius, Vec3 playerPos) { return STATE.consumeMarkWithin(radius, playerPos); }
}
