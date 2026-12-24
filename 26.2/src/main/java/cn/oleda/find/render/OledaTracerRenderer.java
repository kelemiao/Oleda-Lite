package cn.oleda.find.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.world.phys.Vec3;

/** 从 Olela-tools Renderer3D.line 抽取的单线提交路径，不依赖 Olela mod。 */
public final class OledaTracerRenderer {
    private OledaTracerRenderer() {}

    public static void line(VertexConsumer buffer, PoseStack.Pose pose, Vec3 cameraPosition,
            Vec3 worldStart, Vec3 worldEnd, int red, int green, int blue, int alpha, float width) {
        WorldLineGeometry.Segment segment = WorldLineGeometry.segment(worldStart, worldEnd, cameraPosition);
        buffer.addVertex(pose, (float) segment.start().x, (float) segment.start().y, (float) segment.start().z)
                .setColor(red, green, blue, alpha)
                .setNormal(segment.normalX(), segment.normalY(), segment.normalZ())
                .setLineWidth(width);
        buffer.addVertex(pose, (float) segment.end().x, (float) segment.end().y, (float) segment.end().z)
                .setColor(red, green, blue, alpha)
                .setNormal(segment.normalX(), segment.normalY(), segment.normalZ())
                .setLineWidth(width);
    }
}
