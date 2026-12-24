package cn.oleda.find.render;

import net.minecraft.world.phys.Vec3;

/** Pure world-space line math shared by the renderer and its tests. */
public final class WorldLineGeometry {
    private WorldLineGeometry() {}

    public record Segment(Vec3 start, Vec3 end, float normalX, float normalY, float normalZ) {}

    public static Segment segment(Vec3 worldStart, Vec3 worldEnd, Vec3 cameraPos) {
        Vec3 start = worldStart.subtract(cameraPos);
        Vec3 end = worldEnd.subtract(cameraPos);
        Vec3 delta = worldEnd.subtract(worldStart);
        double length = delta.length();
        if (length < 1.0E-6) {
            return new Segment(start, end, 0.0f, 1.0f, 0.0f);
        }
        return new Segment(start, end, (float) (delta.x / length), (float) (delta.y / length),
                (float) (delta.z / length));
    }
}
