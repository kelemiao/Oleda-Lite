package cn.oleda.find.render;

import org.joml.Matrix4f;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.phys.Vec3;

/**
 * 从 Olela-tools Renderer3D.line 抽取的单线提交路径。
 * 它只接收 FinderLite 提供的目标坐标，不依赖 Olela mod 或其状态。
 */
public final class OledaTracerRenderer {
    private OledaTracerRenderer() {}

    public static void line(MultiBufferSource consumers, Matrix4f matrix, Vec3 cameraPosition,
            Vec3 worldStart, Vec3 worldEnd, int red, int green, int blue, int alpha, float width) {
        WorldLineGeometry.Segment segment = WorldLineGeometry.segment(worldStart, worldEnd, cameraPosition);
        VertexConsumer buffer = consumers.getBuffer(OledaRenderLayers.ESP_LINES);
        buffer.addVertex(matrix, (float) segment.start().x, (float) segment.start().y, (float) segment.start().z)
                .setColor(red, green, blue, alpha)
                .setNormal(segment.normalX(), segment.normalY(), segment.normalZ())
                .setLineWidth(width);
        buffer.addVertex(matrix, (float) segment.end().x, (float) segment.end().y, (float) segment.end().z)
                .setColor(red, green, blue, alpha)
                .setNormal(segment.normalX(), segment.normalY(), segment.normalZ())
                .setLineWidth(width);
    }
}
