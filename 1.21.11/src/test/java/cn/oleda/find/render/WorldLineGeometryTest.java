package cn.oleda.find.render;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorldLineGeometryTest {
    @Test
    void convertsWorldEndpointsToCameraRelativeCoordinates() {
        WorldLineGeometry.Segment segment = WorldLineGeometry.segment(
                new Vec3(110, 70, -35), new Vec3(100, 64, -40), new Vec3(100, 64, -40));

        assertEquals(new Vec3(10, 6, 5), segment.start());
        assertEquals(Vec3.ZERO, segment.end());
    }

    @Test
    void calculatesUnitDirectionForLineNormal() {
        WorldLineGeometry.Segment segment = WorldLineGeometry.segment(
                Vec3.ZERO, new Vec3(3, 4, 0), Vec3.ZERO);

        assertEquals(0.6f, segment.normalX(), 0.0001f);
        assertEquals(0.8f, segment.normalY(), 0.0001f);
        assertEquals(0.0f, segment.normalZ(), 0.0001f);
    }

    @Test
    void usesUpNormalForZeroLengthLine() {
        WorldLineGeometry.Segment segment = WorldLineGeometry.segment(
                new Vec3(5, 5, 5), new Vec3(5, 5, 5), Vec3.ZERO);

        assertEquals(0.0f, segment.normalX());
        assertEquals(1.0f, segment.normalY());
        assertEquals(0.0f, segment.normalZ());
    }
}
