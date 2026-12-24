package cn.oleda.find.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class OledaTracerGeometryTest {
    @Test
    void startsOneBlockAheadOfTheCameraAlongItsLookVector() {
        assertEquals(new Vec3(10.8, 64.6, -4.0),
                OledaTracerGeometry.crosshairStart(new Vec3(10.0, 64.0, -4.0), new Vec3(0.8, 0.6, 0.0)));
    }
}
