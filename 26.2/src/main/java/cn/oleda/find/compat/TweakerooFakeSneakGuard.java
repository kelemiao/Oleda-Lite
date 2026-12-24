package cn.oleda.find.compat;

import java.lang.reflect.Method;

import cn.oleda.find.FindConfig;
import cn.oleda.find.OledaFind;
import cn.oleda.find.localflight.BaritoneLocal;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * 兼容守卫：Tweakeroo 的「伪潜行」（{@code tweakFakeSneaking}）与内置寻路（男中音）冲突时自动关掉它。
 *
 * <h2>为什么冲突</h2>
 * Tweakeroo 的伪潜行（{@code tweakFakeSneaking}，默认关；0.27.9 反编译核实）只做一件事：
 * 混进 {@code Player.maybeBackOffFromEdge} 把「贴边判定」对本地玩家恒定为真 ——
 * 于是横向移动在方块边缘被按**潜行防摔**夹住（不掉下去，但也不减速、不下蹲），
 * 纯客户端行为。而男中音（{@code BaritoneLocal}，localflight 起飞前的走位用它）
 * 走位靠正常位移模拟，必要时还要主动走下/跳过边缘 —— 边缘被夹住，
 * 移动执行不出来，寻路就卡住/打转（用户实测）。所以寻路期间把它关掉。
 *
 * <h2>做什么</h2>
 * 每个客户端 tick：①配置没关 ②装了 Tweakeroo ③<b>男中音正在寻路</b> ④伪潜行开着
 * —— 四个条件齐了就地把它关掉（服务器侧无需任何处理，见下）。
 *
 * <ul>
 *   <li><b>只在寻路期间动手</b>：平时怎么用 Tweakeroo 是玩家的自由。关了也不在寻路结束后
 *       自动还原 —— 免得状态来回抖；想再开玩家自己按 Tweakeroo 的快捷键。</li>
 *   <li><b>面向大众自适应</b>：没装 Tweakeroo 的客户端第一次检查后就彻底静默
 *       （一次 mod 查询，之后每 tick 只比一个 int）；反射全程 try/catch，
 *       Tweakeroo 换了内部结构也只是守卫失效，绝不影响游戏。</li>
 * </ul>
 *
 * <h2>服务器侧完全不用管（为什么不用补包）</h2>
 * 伪潜行不碰网络：它不发任何包、也不改 {@code ServerboundPlayerInputPacket} 的输入记录，
 * 服务器根本不知道有这么回事（而 {@code PRESS/RELEASE_SHIFT_KEY} 命令包自 1.21.2 起
 * 已从协议移除）。所以「关掉」就是把那个布尔值翻成 false —— 每个移动步都会重新读它，
 * 立即生效、无需补包、无需任何清理。
 *
 * <p>持久化：运行中关闭会在**退出世界时**随 malilib 的正常存档写进 {@code tweakeroo.json}
 * （进世界时会从磁盘重读配置，所以万一崩溃没存上，下次寻路时守卫会再关一次）。
 * 想再打开，玩家自己按 Tweakeroo 的快捷键就行（该功能默认没绑键）。
 *
 * <h2>为什么用反射而不是编译期依赖</h2>
 * 我们只对 Tweakeroo 的<b>一个开关</b>感兴趣，为此背上一整套 malilib API 的编译依赖不值得，
 * 而且版本一换签名就可能不对。这里把类名/方法名当数据；解析一次，失败就永久放弃
 * （{@link #state} 缓存，不做重复尝试，每 tick 的开销只剩一次 int 比较）。
 */
public final class TweakerooFakeSneakGuard {

    /** Tweakeroo 的功能开关枚举（每条 tweak 一个常量，实现 malilib 的 IConfigBoolean）。 */
    private static final String TOGGLE_CLASS = "fi.dy.masa.tweakeroo.config.FeatureToggle";
    /** 枚举常量名 —— 0.27.9 反编译核实（同族还有 TWEAK_FAKE_SNEAK_PLACEMENT、TWEAK_SNEAK_1_15_2，
     *  所以用精确名，不能按 FAKE_SNEAK 前缀模糊匹配）。 */
    private static final String CONSTANT_NAME = "TWEAK_FAKE_SNEAKING";
    /** malilib 里这条配置的名字（tweakeroo.json 的键名）——常量名对不上时按它找。 */
    private static final String CONFIG_NAME = "tweakFakeSneaking";

    private static final int UNRESOLVED = 0, READY = 1, UNAVAILABLE = 2;
    private static int state = UNRESOLVED;
    private static Object toggle;
    private static Method getter;
    private static Method setter;

    /** 聊天提示每会话只发一次；控制台每次翻转都留痕。 */
    private static boolean notified;

    /** 是不是「我们替玩家关掉的」。流程结束要把玩家原来的开启状态还回去（用户口径 2026-09-23：
     *  「起飞前开了伪潜行的，结束流程后自动帮玩家重新开启，不要提示了」）。 */
    private static boolean disabledByUs;

    private TweakerooFakeSneakGuard() {
    }

    /** 客户端 tick 调用（见 OledaFind 的 END_CLIENT_TICK）。 */
    public static void tick(Minecraft mc) {
        FindConfig cfg = OledaFind.config();
        if (cfg == null || !cfg.tweakerooFakeSneakGuard) return;
        if (state == UNAVAILABLE) return;
        if (state == UNRESOLVED && !resolve()) return;
        // 只有男中音在寻路时才动手（其余时间不碰玩家的 Tweakeroo 设置）
        if (!BaritoneLocal.isPathing()) return;
        try {
            if (!Boolean.TRUE.equals(getter.invoke(toggle))) return;
            setter.invoke(toggle, false);
            disabledByUs = true;
            System.out.println("[Oleda] 检测到 Tweakeroo 伪潜行开启，男中音寻路中 —— 已自动关闭");
            notifyOnce(mc);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Tweakeroo 内部结构变了：守卫失效即可，绝不影响游戏
            state = UNAVAILABLE;
            toggle = null;
            getter = null;
            setter = null;
        }
    }

    /**
     * 飞行流程结束时调用：把守卫替玩家关掉的伪潜行**静默**还原成开启（不弹任何提示）。
     * 只还原「确实是我们关的」那一次 —— 玩家自己中途又按开的，这里不动。
     */
    public static void restoreIfDisabledByUs() {
        if (!disabledByUs || state != READY || toggle == null || setter == null) return;
        disabledByUs = false;
        try {
            setter.invoke(toggle, true);
            System.out.println("[Oleda] 飞行流程结束 —— 已还原 Tweakeroo 伪潜行(静默)");
        } catch (ReflectiveOperationException | RuntimeException e) {
            state = UNAVAILABLE;
            toggle = null;
            getter = null;
            setter = null;
        }
    }

    /** 解析一次反射句柄；失败（没装 / 结构变了）永久放弃。 */
    private static boolean resolve() {
        state = UNAVAILABLE;
        try {
            if (!FabricLoader.getInstance().isModLoaded("tweakeroo")) {
                return false;
            }
            Class<?> featureToggle = Class.forName(TOGGLE_CLASS);
            for (Object constant : featureToggle.getEnumConstants()) {
                if (!isFakeSneak(constant)) continue;
                // malilib 的 IConfigBoolean：getBooleanValue()Z / setBooleanValue(Z)V
                Method g = constant.getClass().getMethod("getBooleanValue");
                Method s = constant.getClass().getMethod("setBooleanValue", boolean.class);
                toggle = constant;
                getter = g;
                setter = s;
                state = READY;
                return true;
            }
            System.out.println("[Oleda] Tweakeroo 里没找到 " + CONFIG_NAME + " 开关，伪潜行守卫不启用");
        } catch (Throwable t) {
            // 类加载 / 反射失败：守卫失效，不影响游戏
            System.out.println("[Oleda] Tweakeroo 伪潜行守卫不可用: " + t);
        }
        return false;
    }

    /** 这条开关是不是伪潜行：枚举常量名精确匹配优先，退化到 malilib 配置名。 */
    private static boolean isFakeSneak(Object constant) {
        if (constant instanceof Enum<?> e && CONSTANT_NAME.equals(e.name())) return true;
        try {
            Object name = constant.getClass().getMethod("getName").invoke(constant);
            return CONFIG_NAME.equals(name);
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    /** 每会话一次的聊天提示（控制台的每次都有）。 */
    private static void notifyOnce(Minecraft mc) {
        if (notified || mc.player == null) return;
        notified = true;
        // 只写日志不进聊天(用户口径 2026-09-26:这类灰色提示太吵)
        System.out.println("[Oleda][compat] 已自动关闭 Tweakeroo 的伪潜行(男中音寻路中,防止冲突)");
    }
}
