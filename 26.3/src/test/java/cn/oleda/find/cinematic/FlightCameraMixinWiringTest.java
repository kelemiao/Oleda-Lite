package cn.oleda.find.cinematic;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

class FlightCameraMixinWiringTest {

    @Test
    void overridesTheCameraAfterItAlignsToThePlayer() throws ReflectiveOperationException {
        Camera.class.getDeclaredMethod("alignWithEntity", float.class);
        Camera.class.getDeclaredMethod("setPosition", Vec3.class);
        Camera.class.getDeclaredMethod("setRotation", float.class, float.class);

        Class<?> mixin = Class.forName("cn.oleda.find.mixin.B");
        Method handler = mixin.getDeclaredMethod("oleda$holdCamera", float.class, CallbackInfo.class);
        Inject injection = handler.getAnnotation(Inject.class);

        assertEquals("alignWithEntity", injection.method()[0]);
        assertEquals("TAIL", injection.at()[0].value());
        assertEquals(1, injection.require());
    }
}
