package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.model.HumanoidModel.ArmPose;
import org.junit.jupiter.api.Test;

/**
 * 2026-12-20 主人:「我只让你在开启激流烟花模式下的外观化成正常握持」「即便服务器看到的你是正在蓄力,
 * 但你客户端看到的自己不能是蓄力姿势」;同日看截图:「你这只是把玩家模型的手放下了吧,这根本不是正常握持的姿势」。
 * 自动飞行的蓄力姿势不归这里管(1.13.134 改过,主人要求改回 1.13.133)。
 */
class FlightPosePolicyTest {
    @Test
    void onlyTheChargePoseIsReplacedByTheHeldPose() {
        // 第一版只清了 isUsingItem / ticksUsingItem,手臂照旧是 THROW_TRIDENT:蓄力姿势是靠这个替换去掉的。
        assertEquals("ITEM", FlightPosePolicy.heldPose("THROW_TRIDENT"), "蓄力 → 正常握持");
        assertEquals("ITEM", FlightPosePolicy.heldPose("ITEM"), "副手 / 已经是握持:不动");
        assertEquals("EMPTY", FlightPosePolicy.heldPose("EMPTY"), "空手:不动");
        assertEquals("BLOCK", FlightPosePolicy.heldPose("BLOCK"), "别的使用姿势:不动");
        assertEquals("EAT", FlightPosePolicy.heldPose("EAT"), "副手吃东西:不动");
    }

    @Test
    void theChargePoseIsToldApartByName() {
        assertTrue(FlightPosePolicy.isChargePose("THROW_TRIDENT"), "javap 实证:使用中的三叉戟 → THROW_TRIDENT");
        assertFalse(FlightPosePolicy.isChargePose("ITEM"), "拿着但没在用 → ITEM,不是蓄力");
        assertFalse(FlightPosePolicy.isChargePose("BLOCK"));
        assertFalse(FlightPosePolicy.isChargePose(null));
    }

    @Test
    void theEnumVariantReturnsTheRealHeldPoseConstant() {
        // mixin 写回渲染状态用的是这一版:换的必须是游戏自己的 ArmPose.ITEM,不是名字像的别的东西。
        assertSame(ArmPose.ITEM, FlightPosePolicy.heldPose(ArmPose.THROW_TRIDENT), "蓄力 → ITEM");
        assertSame(ArmPose.BLOCK, FlightPosePolicy.heldPose(ArmPose.BLOCK), "别的姿势原样返回同一个枚举");
        assertSame(ArmPose.EMPTY, FlightPosePolicy.heldPose(ArmPose.EMPTY), "空手原样返回同一个枚举");
    }

    @Test
    void onlyTheTwoThirdPersonHandContextsGetTheHeldModel() {
        // 三叉戟的模型是原版按「正在使用」属性选的;只有第三人称手里那两个场景替它回答「没在用」。
        assertTrue(FlightPosePolicy.thirdPersonHand("THIRD_PERSON_RIGHT_HAND"));
        assertTrue(FlightPosePolicy.thirdPersonHand("THIRD_PERSON_LEFT_HAND"), "左撇子的主手走左手");
        assertFalse(FlightPosePolicy.thirdPersonHand("FIRST_PERSON_RIGHT_HAND"), "第一人称的手另有自己的 mixin");
        assertFalse(FlightPosePolicy.thirdPersonHand("FIRST_PERSON_LEFT_HAND"));
        assertFalse(FlightPosePolicy.thirdPersonHand("GUI"), "物品栏图标");
        assertFalse(FlightPosePolicy.thirdPersonHand("GROUND"), "掉落在地上的");
        assertFalse(FlightPosePolicy.thirdPersonHand("FIXED"), "展示框里的");
        assertFalse(FlightPosePolicy.thirdPersonHand(null));
        assertFalse(FlightPosePolicy.thirdPersonHand("third_person_right_hand"), "按原版枚举名精确匹配,不做大小写宽容");
    }
}
