package cn.oleda.find.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 第一人称 use pose 门读同步 flag(LivingEntity.isUsingItem),
 * 客户端 startUsingItem 跳过 flag 设置,只能显式立 flag(纯本地,零网络包)。
 * (accesswidener 在本工程未生效:validateAccessWidener NO-SOURCE,故走 mixin)
 */
@Mixin(LivingEntity.class)
public interface G {
	@Invoker("setLivingEntityFlag")
	void oledaSetLivingEntityFlag(int mask, boolean value);
}
