package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Mixins cannot run in a unit test, so this pins their wiring by reading the source, the same way
 * LaunchIntegrityCheckWiringTest does. It is what catches "compiles but does not change the pose",
 * and — since 2026-12-20 — "the automatic flight's pose was changed again".
 *
 * 2026-12-20 主人:「自动飞行不要覆盖,我只让你在开启激流烟花模式下的外观化成正常握持,自动飞行部分给我改回133」;
 * 同日看 1.13.137 的截图:「你这只是把玩家模型的手放下了吧,这根本不是正常握持的姿势」。
 */
class FlightPoseWiringTest {
    private static final Path MAIN = Path.of("src/main/java/cn/oleda/find");

    @Test
    void theThirdPersonMixinFollowsTheOptInModeAndNothingElse() throws Exception {
        String mixin = Files.readString(MAIN.resolve("mixin/FlightTridentPoseMixin.java"), StandardCharsets.UTF_8);
        String registry = Files.readString(Path.of("src/main/resources/oleda.mixins.json"), StandardCharsets.UTF_8);

        assertTrue(mixin.contains("@Mixin(value = AvatarRenderer.class"), "挂在玩家渲染器上");
        assertTrue(mixin.contains("method = \"extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V\""),
                "注入在三方姿势写完之后");
        assertTrue(mixin.contains("at = @At(\"RETURN\")"), "必须在方法返回处:那时手臂姿势已经算好");
        assertTrue(mixin.contains("if (player == null || avatar != player) return;"), "只改本地玩家自己");
        assertTrue(mixin.contains("if (!RiptideFireworkController.forceNormalFirstPersonHand(player, InteractionHand.MAIN_HAND)) return;"),
                "只在激流烟花模式拥有主手三叉戟时(模式在自动飞行期间被挂起,所以飞行中恒为 false)");
        assertTrue(mixin.contains("if (!FlightPosePolicy.isChargePose(state.rightArmPose.name())) return;"),
                "没在摆蓄力姿势就什么都不碰(副手吃东西等别的动画要留着)");
        assertTrue(mixin.contains("state.rightArmPose = FlightPosePolicy.heldPose(state.rightArmPose);"), "主手姿势要写回");
        assertTrue(mixin.contains("state.leftArmPose = FlightPosePolicy.heldPose(state.leftArmPose);"), "另一只手也要过一遍");
        assertTrue(mixin.contains("state.isUsingItem = false;") && mixin.contains("state.ticksUsingItem = 0f;"),
                "使用标志一并清掉(摆臂 / 手里物品的渲染读它)");
        assertFalse(mixin.contains("LocalFlightManager"), "自动飞行不归这个 mixin 管");
        assertFalse(mixin.contains("chargeVisualActive"), "1.13.134 的「自动飞行拥有的蓄力」规则已按主人要求撤掉");
        assertTrue(registry.contains("\"FlightTridentPoseMixin\""), "要注册进 oleda.mixins.json");
    }

    @Test
    void theHeldModelMixinAnswersNotUsingForTheOwnMainHandTridentInThirdPersonOnly() throws Exception {
        // 1.13.137 只放下了手臂。三叉戟的模型是原版按「正在使用」属性选的,那个属性问的是实体 —— 这里让它回答「没在用」。
        String mixin = Files.readString(MAIN.resolve("mixin/FlightTridentModelMixin.java"), StandardCharsets.UTF_8);
        String registry = Files.readString(Path.of("src/main/resources/oleda.mixins.json"), StandardCharsets.UTF_8);
        assertTrue(mixin.contains("@Mixin(value = IsUsingItem.class"), "挂在原版的「正在使用」属性上(三个版本同一个类)");
        assertTrue(mixin.contains("method = \"get\""));
        assertTrue(mixin.contains("target = \"Lnet/minecraft/world/entity/LivingEntity;isUsingItem()Z\""), "改的是它问实体的那一处");
        assertTrue(mixin.contains("if (player == null || entity != player) return original;"), "只改本地玩家自己");
        assertTrue(mixin.contains("if (!FlightPosePolicy.thirdPersonHand(context.name())) return original;"),
                "只管第三人称手里的两个场景:第一人称的手、物品栏图标不动");
        assertTrue(mixin.contains("if (stack != player.getMainHandItem()) return original;"), "只管主手那一把");
        // 整句钉住(含「模式拥有 → false」的方向):判反的话模式没开时才改,开了反而不改。
        String flat = mixin.replaceAll("\\s+", " ");
        assertTrue(flat.contains("return RiptideFireworkController.forceNormalFirstPersonHand(player, InteractionHand.MAIN_HAND)"
                + " ? false : original;"), "和手臂、第一人称同一条规则(自动飞行期间为 false)");
        assertEquals(1, mixin.split("\\? false : original;", -1).length - 1, "模式拥有主手三叉戟 → 按「没在用」回答,其余原样");
        assertFalse(mixin.contains("LocalFlightManager"), "自动飞行不归这个 mixin 管");
        assertTrue(registry.contains("\"FlightTridentModelMixin\""), "要注册进 oleda.mixins.json");
    }

    @Test
    void theFirstPersonMixinIsBackToIts113133Shape() throws Exception {
        // 1.13.133 的样子:两个注入点只用激流烟花模式自己的规则,自动飞行的蓄力照旧翻成蓄力姿势。
        String mixin = Files.readString(MAIN.resolve("mixin/RiptideFireworkItemInHandMixin.java"), StandardCharsets.UTF_8);
        int calls = mixin.split("RiptideFireworkController\\.forceNormalFirstPersonHand\\(", -1).length - 1;
        assertEquals(2, calls, "isUsingItem 和 isAutoSpinAttack 两个注入点各判一次");
        int hidden = mixin.split("\\? false : original;", -1).length - 1;
        assertEquals(2, hidden, "两个注入点都是「模式拥有主手三叉戟 → 按没在用画」");
        assertFalse(mixin.contains("LocalFlightManager"), "自动飞行的条件(1.13.134 加的)要拿掉");
        assertFalse(mixin.contains("FlightPosePolicy"), "第一人称不再借第三人称的规则");
        assertFalse(mixin.contains("oleda$normalHand"), "1.13.134 加的合成判定要拿掉");
    }

    @Test
    void automaticFlightNoLongerHasAHeldPoseRuleAnywhere() throws Exception {
        // 主人:「自动飞行部分给我改回133」—— 整个 main 源码里不再有任何「自动飞行蓄力 → 握持」的判定。
        String policy = Files.readString(MAIN.resolve("localflight/FlightPosePolicy.java"), StandardCharsets.UTF_8);
        assertFalse(policy.contains("hideCharge"), "自动飞行的蓄力规则(1.13.134 加的)已删");
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(MAIN)) {
            for (Path file : (Iterable<Path>) walk.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains("hideCharge") || text.contains("chargeOwnedByFlight")) {
                    offenders.add(file.toString());
                }
            }
        }
        assertTrue(offenders.isEmpty(), "还有地方在用自动飞行的握持规则: " + offenders);
    }
}
