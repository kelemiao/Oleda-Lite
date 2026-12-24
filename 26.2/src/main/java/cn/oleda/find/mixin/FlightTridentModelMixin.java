package cn.oleda.find.mixin;

import cn.oleda.find.localflight.FlightPosePolicy;
import cn.oleda.find.localflight.RiptideFireworkController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.item.properties.conditional.IsUsingItem;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Own model in third person / a free camera (2026-12-20, 1.13.138): while the opt-in riptide firework
 * mode owns the main-hand trident, the trident in the charge is drawn with the vanilla "holding a
 * trident" MODEL. Lowering the arm ({@code FlightTridentPoseMixin}) is only half of the look.
 *
 * <p>Via the vanilla assets of 1.21.11 / 26.2 / 26.3 and javap on the three mapped jars:
 * {@code items/trident.json} picks the base model on the {@code minecraft:using_item} property —
 * {@code item/trident_throwing} while the item is in use (third-person right hand: rotation 0 / 90 / 180,
 * the head pointing back and down), {@code item/trident_in_hand} otherwise (rotation 0 / 60 / 0, the
 * head forward and up). That property ({@code IsUsingItem.get}, identical in the three versions) asks
 * the ENTITY, not the render state: {@code entity.isUsingItem() && entity.getUseItem() == stack}.
 * 1.13.137 only rewrote the render state, so the arm went down while the trident kept the throwing
 * model (the owner's first screenshot).
 *
 * <p>So answer "not using" for the local player's own main-hand stack in the two third-person hand
 * contexts while the mode owns it. Same rule as the first-person hand
 * ({@code RiptideFireworkController.forceNormalFirstPersonHand}): the mode is suspended while
 * automatic flight runs, so automatic flight keeps the vanilla charge look exactly as in 1.13.133.
 * First person, GUI / ground icons and every other entity keep the vanilla answer; the server still
 * sees the charge and settles the riptide as usual.
 */
@Mixin(value = IsUsingItem.class, priority = 1_100)
public abstract class FlightTridentModelMixin {
    @ModifyExpressionValue(
            method = "get",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;isUsingItem()Z"))
    private boolean oleda$heldModelInsteadOfThrowing(boolean original, ItemStack stack, ClientLevel level,
                                                     LivingEntity entity, int seed, ItemDisplayContext context) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc == null ? null : mc.player;
        if (player == null || entity != player) return original;
        // 只管第三人称手里的那两个场景:第一人称的手、物品栏图标照旧。
        if (!FlightPosePolicy.thirdPersonHand(context.name())) return original;
        // 只管主手那一把(激流烟花模式只认主手三叉戟);副手、别的物品一律原样回答。
        if (stack != player.getMainHandItem()) return original;
        return RiptideFireworkController.forceNormalFirstPersonHand(player, InteractionHand.MAIN_HAND)
                ? false : original;
    }
}
