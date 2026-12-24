package cn.oleda.find.mixin;

import cn.oleda.find.localflight.FlightPosePolicy;
import cn.oleda.find.localflight.RiptideFireworkController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Avatar;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Own model in third person / a free camera (2026-12-20): while the opt-in riptide firework mode owns the
 * main-hand trident, the player model and the trident in its hand are drawn the vanilla "holding a
 * trident" way instead of the charge — the server still sees the charge and settles the riptide as usual.
 *
 * <p>Same rule as the first-person hand (RiptideFireworkItemInHandMixin →
 * RiptideFireworkController.forceNormalFirstPersonHand): mode on, main hand holds a trident. The mode is
 * suspended while automatic flight runs, so this mixin never fires during a flight: automatic flight
 * charges and shows the vanilla charge pose in first and third person exactly as in 1.13.133. (1.13.134
 * had hidden the flight's own charge here; the owner asked for that part to be put back.)
 *
 * <p>Via javap on the three mapped jars: AvatarRenderer.extractRenderState copies the arm pose from
 * the ENTITY (used hand + remaining ticks + use animation). A trident in use reports TRIDENT, which
 * maps to ArmPose.THROW_TRIDENT (the raised charge, also read by ItemInHandLayer for the held item);
 * a trident merely held is not in ItemTags.SPEARS and maps to ArmPose.ITEM. The riptide spin does not
 * raise the arm (getArmPose has no spin branch; the spin only turns the body). The render state's
 * isUsingItem / ticksUsingItem do NOT drive the trident arm pose (a first version only cleared those
 * and changed nothing).
 *
 * <p>This mixin lowers the arm only. The trident's MODEL is picked by the vanilla item model from the
 * {@code minecraft:using_item} property, which asks the entity — so 1.13.137 still drew the throwing
 * model with the arm down. {@code FlightTridentModelMixin} answers that question with "not using";
 * the two together give exactly the vanilla "merely holding a trident" look.
 *
 * <p>Only the per-frame render state is touched, and only while the charge pose is actually showing:
 * anything else the mode lets the model do (eating with the off hand) keeps its own animation.
 */
@Mixin(value = AvatarRenderer.class, priority = 1_100)
public abstract class FlightTridentPoseMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("RETURN"))
    private void oleda$drawHeldTridentInsteadOfCharge(Avatar avatar, AvatarRenderState state, float partialTick,
                                                      CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc == null ? null : mc.player;
        if (player == null || avatar != player) return;
        // 激流烟花模式拥有主手三叉戟时才动手(自动飞行期间模式被挂起,这里恒为 false)。
        if (!RiptideFireworkController.forceNormalFirstPersonHand(player, InteractionHand.MAIN_HAND)) return;
        // 没在摆蓄力姿势就什么都不碰:副手吃东西等别的动画原样保留。
        if (!FlightPosePolicy.isChargePose(state.rightArmPose.name())) return;
        state.rightArmPose = FlightPosePolicy.heldPose(state.rightArmPose);
        state.leftArmPose = FlightPosePolicy.heldPose(state.leftArmPose);
        // Vanilla "not using": the walk/swim arm swing and the held-item layer read these.
        state.isUsingItem = false;
        state.ticksUsingItem = 0f;
    }
}
