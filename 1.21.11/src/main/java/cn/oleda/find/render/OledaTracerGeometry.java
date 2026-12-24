package cn.oleda.find.render;

import net.minecraft.world.phys.Vec3;

/** Olela-tools 的准星起点计算，保留在 FinderLite 自身命名空间。 */
public final class OledaTracerGeometry {
    private OledaTracerGeometry() {}

    public static Vec3 crosshairStart(Vec3 cameraPosition, Vec3 cameraForward) {
        return cameraPosition.add(cameraForward);
    }
}
