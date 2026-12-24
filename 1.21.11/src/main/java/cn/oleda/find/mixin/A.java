package cn.oleda.find.mixin;

import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Camera 接管访问器(自家命名空间,与其他 mod 的同类 accessor 零冲突)。 */
@Mixin(Camera.class)
public interface A {
	@Invoker("setPosition")
	void oleda$setPosition(Vec3 pos);

	@Invoker("setRotation")
	void oleda$setRotation(float yaw, float pitch);
}
