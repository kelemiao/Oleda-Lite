package cn.oleda.find.localflight;

/**
 * 「正常握持三叉戟」的客户端外观(2026-12-20 主人:「我只让你在开启激流烟花模式下的外观化成正常握持」
 * 「即便服务器看到的你是正在蓄力,但你客户端看到的自己不能是蓄力姿势」)。纯计算,便于单测;真正改渲染的地方在
 * {@code mixin.FlightTridentPoseMixin}(第三人称 / 自由视角里自己模型的手臂)、
 * {@code mixin.FlightTridentModelMixin}(第三人称手里那把三叉戟的模型)和
 * {@code mixin.RiptideFireworkItemInHandMixin}(第一人称的手)。
 *
 * <p>只管激流烟花模式({@code RiptideFireworkController})拥有的主手三叉戟,只动渲染:实体身上的使用状态原样保留,
 * 服务端照常结算激流。自动飞行不归这里管 —— 它蓄力时第一人称、第三人称都按原版摆蓄力姿势,和 1.13.133 一样
 * (1.13.134 曾把自动飞行也改成握持,主人要求改回)。
 */
public final class FlightPosePolicy {
    private FlightPosePolicy() {
    }

    /** 蓄力时主手的手臂姿势(javap 实证:使用中的三叉戟 → ArmPose.THROW_TRIDENT;只在这一段抬手,激流旋转时不抬)。 */
    public static final String CHARGE_POSE = "THROW_TRIDENT";
    /** 原版「拿着三叉戟但没在用」的手臂姿势(三叉戟不在 ItemTags.SPEARS 里 → ArmPose.ITEM)。 */
    public static final String HELD_POSE = "ITEM";
    /** 第三人称右手里物品的显示场景。 */
    public static final String THIRD_PERSON_RIGHT_HAND = "THIRD_PERSON_RIGHT_HAND";
    /** 第三人称左手里物品的显示场景:左撇子的主手走这边。 */
    public static final String THIRD_PERSON_LEFT_HAND = "THIRD_PERSON_LEFT_HAND";

    /** 这只手现在摆的是不是蓄力姿势。用枚举名字判断,规则本身不依赖 Minecraft 的类,单测能在没有游戏的类路径上跑。 */
    public static boolean isChargePose(String pose) {
        return CHARGE_POSE.equals(pose);
    }

    /**
     * 把一只手的姿势换成「正常握持」:只有蓄力姿势(THROW_TRIDENT)被换,其它姿势原样返回。
     *
     * @return 要写进渲染状态的新姿势名字;等于 {@code pose} 时表示不用改
     */
    public static String heldPose(String pose) {
        return isChargePose(pose) ? HELD_POSE : pose;
    }

    /** {@link #heldPose(String)} 的枚举版,给渲染状态用(mixin 调用)。 */
    public static net.minecraft.client.model.HumanoidModel.ArmPose heldPose(
            net.minecraft.client.model.HumanoidModel.ArmPose pose) {
        String wanted = heldPose(pose.name());
        for (net.minecraft.client.model.HumanoidModel.ArmPose candidate
                : net.minecraft.client.model.HumanoidModel.ArmPose.values()) {
            if (candidate.name().equals(wanted)) return candidate;
        }
        return pose;
    }

    /**
     * 这个显示场景要不要按「没在用」给主手三叉戟选模型(2026-12-20 主人:「你这只是把玩家模型的手放下了吧,
     * 这根本不是正常握持的姿势」):只有第三人称手里的那两个。第一人称的手、物品栏 / 掉落物图标
     * (它们本来就不显示蓄力)一律不动。
     */
    public static boolean thirdPersonHand(String displayContext) {
        return THIRD_PERSON_RIGHT_HAND.equals(displayContext) || THIRD_PERSON_LEFT_HAND.equals(displayContext);
    }
}
