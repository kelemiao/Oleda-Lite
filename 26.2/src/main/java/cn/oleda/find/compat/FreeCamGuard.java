package cn.oleda.find.compat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.Minecraft;

/**
 * 自动飞行的「灵魂出窍」守卫:下单之后、黑幕完全不透明了、飞行流程开始之前,把开着的自由视角类功能关掉。
 *
 * <h2>为什么</h2>
 * 2026-12-20 主人:「灵魂出窍情况下依然起飞失败（直接改为识别到灵魂出窍状态直接自动关闭灵魂出窍）」
 * 「灵魂出窍用的是tweakeroo的,当然有可能其他mod也有类似功能,一起适配,直接关掉」。
 * Tweakeroo 的自由视角（{@code tweakFreeCamera}，0.27.9 / 0.29.5 / 0.30.1 反编译核实）开着时：
 * 鼠标转的是镜头、不是人（抬不了视角），{@code LocalPlayer.tick} 期间输入被换成一份空输入
 * （{@code MixinClientPlayerEntity_freeCam} → {@code DummyMovementInput}），而激流是沿玩家自己的视角发射的 ——
 * 所以开着它起飞必然失败。别的 freecam 模组同理。
 *
 * <h2>时机（只在这一处）</h2>
 * 同日主人纠正时机:「我让你自动关闭灵魂出窍是让你在下单自动飞行后进入飞行流程前自动关闭灵魂出窍，
 * 没有让你在其他时机关闭灵魂出窍（注意这个关闭的时机，要在黑幕完全不透明后自动关闭灵魂出窍）」。
 * 所以调用点是 {@code LocalFlightManager.tick} 的「准备闸」:下单后流程在 DISMOUNT / GEAR_CHECK / PRE_TRANSIT
 * 前面等两件事 ——
 * <ol>
 *   <li>遮罩功能开着时等黑幕全不透明（原本就有:玩家不该看见后面的传送 / 寻路 / 对准）；</li>
 *   <li>{@link #releaseAutomaticFlight()} 返回 true:已知的自由视角都关掉了。</li>
 * </ol>
 * 黑了之后再关,镜头弹回玩家身上也看不见;遮罩功能关着时不等黑,仍然在下单之后、流程开始之前关。
 * 每个开关第一次请它关时写一条日志;请了 {@link #GIVE_UP_TICKS} 个 tick 还开着就当作关不掉
 * （放行并写日志）,绝不把一趟飞行卡死。
 * 1.13.137 曾在激流烟花模式开着时每个 tick 都关（模式自己飞的时候也关）,主人明确不要其它时机 —— 1.13.138 去掉。
 *
 * <h2>关法</h2>
 * 查到开着的就关,关法一律等价于「按它自己的开关键」：
 * <ul>
 *   <li>Tweakeroo 自由视角：{@code FeatureToggle.TWEAK_FREE_CAMERA.setBooleanValue(false)}
 *       —— 和它的快捷键走同一个 {@code onValueChanged}，镜头和输入由它自己收回去。</li>
 *   <li>Camera Utils 分离镜头：{@code ClientConfig.detached = false}
 *       —— 它自己按 F5 退出分离时就是这么做的（{@code CameraTypeMixin.cycle}）。</li>
 *   <li>Freecam（含 Freecam (Fair Play) 分支，同一个类）：{@code Freecam.isEnabled()} →
 *       {@code Freecam.disableNextTick()} —— 它对外公开的「下一 tick 关」，收尾走它自己的 {@code toggle()}。</li>
 *   <li>FreeCamMC：{@code FreeCam.getInstance().isEnabled()} → {@code disable()}。</li>
 *   <li>Camera Tweaks：{@code Freecam.pos != null}（它没有 enabled 字段：开启时 setPosition、关闭时置 null）
 *       → {@code Freecam.disable()}。</li>
 *   <li>Easy Freecam：{@code FreecamController.isEnabled()} → 它私有的 {@code disable(mc, true)}（按键关法）。</li>
 * </ul>
 * <b>关了不还原</b>：飞行途中玩家再把它打开是自己的事,这一趟不会再关（下一次下单才会）。
 *
 * <h2>边界</h2>
 * <ul>
 *   <li><b>只写日志不进聊天</b>（主人 2026-09-26 的口径：这类灰色提示太吵）。</li>
 *   <li><b>全程反射、不做编译期依赖</b>：类名 / 方法名当数据；没装的模组一次 {@code ClassNotFoundException}
 *       就永久静默。哪个开关在查询或关闭时抛了异常，或者请它关了 {@link #GIVE_UP_TICKS} 个 tick 还开着，
 *       就把那个开关移除、留一条日志，绝不影响游戏。</li>
 * </ul>
 * Tweakeroo 三个版本和 Camera Utils 1.1.2 是对着主人实例里装的 jar 核实的（2026-12-20 19:58 主人 1.21.11
 * 实例的日志里见过守卫真的关掉 Tweakeroo 自由视角）;后五个是 2026-12-20 从 Modrinth
 * 的 1.21.11 Fabric 版 jar 反编译核实的（Freecam 1.6.1、Legacy Freecam 2.0.0、FreeCamMC 1.2.0、
 * Camera Tweaks 1.11.2、Easy Freecam 1.1），主人的三个实例里都没装、没进游戏跑过。
 */
public final class FreeCamGuard {

    /** 一个「灵魂出窍」类功能的最小抽象。真实实现走反射；单测用假实现。 */
    public interface Switch {
        /** 玩家看得懂的名字，写日志用。 */
        String label();

        /** 现在开着没。 */
        boolean active() throws ReflectiveOperationException;

        /** 关掉，等价于按它自己的开关键。只在 {@link #active()} 为真时被调用。 */
        void turnOff() throws ReflectiveOperationException;
    }

    /** 请它关之后，过了这么多 tick（5 秒）还开着就当作关不掉：放行并写日志，不卡住飞行。 */
    static final int GIVE_UP_TICKS = 100;

    private static boolean resolved;
    private static List<Switch> switches = List.of();
    /** 已经请它关、还没看到它真的关掉的开关：名字 → 请它关的那个 tick。 */
    private static final Map<String, Long> pending = new HashMap<>();
    private static long ticks;

    private FreeCamGuard() {
    }

    /** 新的一趟下单时调（{@code LocalFlightManager.start}）：上一趟没等到结果的请求作废,免得它的期限算到这一趟头上。 */
    public static void forgetAsked() {
        forgetAsked(pending);
    }

    /** {@link #forgetAsked()} 的本体（单测直接传表）。 */
    static void forgetAsked(Map<String, Long> pending) {
        pending.clear();
    }

    /**
     * 准备闸每个客户端 tick 调一次（黑幕已经全不透明之后），直到它返回 true：已知的「灵魂出窍」类开关都关掉了才放行。
     * 一个已知的模组都没装时直接放行。
     */
    public static boolean releaseAutomaticFlight() {
        if (!resolved) {
            resolved = true;
            switches = resolve();
        }
        if (switches.isEmpty()) {
            return true;
        }
        ticks++;
        return release(switches, ticks, pending);
    }

    /** {@link #releaseAutomaticFlight()} 的判定部分（单测用假开关）：关掉开着的，返回「没有还开着的」。 */
    static boolean release(List<Switch> switches, long tick, Map<String, Long> pending) {
        List<String> turnedOff = disableActive(switches, tick, pending);
        for (String label : turnedOff) {
            System.out.println("[Oleda][compat] 自动飞行:黑幕不透明后检测到 " + label + " 开着 —— 已自动关闭");
        }
        return pending.isEmpty();
    }

    /**
     * 关掉所有开着的开关，返回这次刚请它关的名字（只在第一次请求时报，之后每个 tick 再请一次直到它真的关了）。
     * 查询 / 关闭时抛异常的开关、请了 {@link #GIVE_UP_TICKS} 个 tick 还开着的开关，当场从 {@code switches}
     * 里移除并写一条日志；同一个列表里的其它开关照常处理。
     */
    static List<String> disableActive(List<Switch> switches, long tick, Map<String, Long> pending) {
        List<String> turnedOff = new ArrayList<>();
        List<Switch> broken = new ArrayList<>();
        for (Switch s : switches) {
            try {
                if (!s.active()) {
                    pending.remove(s.label());
                    continue;
                }
                Long asked = pending.get(s.label());
                if (asked != null && tick - asked >= GIVE_UP_TICKS) {
                    System.out.println("[Oleda][compat] " + s.label() + " 请它关了 " + GIVE_UP_TICKS
                            + " 个 tick 还开着，以后不再查它");
                    pending.remove(s.label());
                    broken.add(s);
                    continue;
                }
                s.turnOff();
                if (asked == null) {
                    pending.put(s.label(), tick);
                    turnedOff.add(s.label());
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                // 模组内部结构变了，或它自己的收尾代码抛了异常：这个开关作废即可，绝不影响游戏
                System.out.println("[Oleda][compat] " + s.label() + " 关不掉，以后不再查它: " + e);
                pending.remove(s.label());
                broken.add(s);
            }
        }
        switches.removeAll(broken);
        return turnedOff;
    }

    /** 解析一次：只收「装了、而且结构对得上」的开关。顺序就是检查顺序，主人实例里装的排前面。 */
    static List<Switch> resolve() {
        List<Switch> out = new ArrayList<>();
        add(out, "Tweakeroo 自由视角", FreeCamGuard::tweakeroo);
        add(out, "Camera Utils 分离镜头", FreeCamGuard::cameraUtils);
        add(out, "Freecam", () -> freecam("Freecam"));
        add(out, "Freecam (Fair Play)", () -> freecam("Freecam (Fair Play)"));
        add(out, "FreeCamMC", FreeCamGuard::freeCamMc);
        add(out, "Camera Tweaks 自由镜头", FreeCamGuard::cameraTweaks);
        add(out, "Easy Freecam", FreeCamGuard::easyFreecam);
        return out;
    }

    private interface Factory {
        Switch create() throws ReflectiveOperationException;
    }

    private static void add(List<Switch> out, String label, Factory factory) {
        try {
            out.add(factory.create());
        } catch (ClassNotFoundException notInstalled) {
            // 没装这个模组
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            System.out.println("[Oleda][compat] " + label + " 的灵魂出窍守卫不可用: " + e);
        }
    }

    // Tweakeroo：FeatureToggle 枚举里的 TWEAK_FREE_CAMERA；malilib 的 IConfigBoolean 是 getBooleanValue()Z / setBooleanValue(Z)V。
    private static Switch tweakeroo() throws ReflectiveOperationException {
        Class<?> featureToggle = Class.forName("fi.dy.masa.tweakeroo.config.FeatureToggle");
        Object found = null;
        Method getter = null;
        Method setter = null;
        for (Object constant : featureToggle.getEnumConstants()) {
            // 枚举常量名精确匹配优先，退化到 malilib 配置名
            boolean match = constant instanceof Enum<?> e && "TWEAK_FREE_CAMERA".equals(e.name());
            if (!match) {
                match = "tweakFreeCamera".equals(constant.getClass().getMethod("getName").invoke(constant));
            }
            if (!match) continue;
            found = constant;
            getter = constant.getClass().getMethod("getBooleanValue");
            setter = constant.getClass().getMethod("setBooleanValue", boolean.class);
            break;
        }
        if (found == null) throw new IllegalStateException("Tweakeroo 里没找到自由视角开关");
        final Object toggle = found;
        final Method get = getter;
        final Method set = setter;
        return new Switch() {
            @Override
            public String label() {
                return "Tweakeroo 自由视角";
            }

            @Override
            public boolean active() throws ReflectiveOperationException {
                return (Boolean) get.invoke(toggle);
            }

            @Override
            public void turnOff() throws ReflectiveOperationException {
                set.invoke(toggle, false);
            }
        };
    }

    // Camera Utils：public static boolean ClientConfig.detached，它的 mixin 每帧读它。
    private static Switch cameraUtils() throws ReflectiveOperationException {
        final Field detached = Class.forName("de.maxhenkel.camerautils.config.ClientConfig").getField("detached");
        return new Switch() {
            @Override
            public String label() {
                return "Camera Utils 分离镜头";
            }

            @Override
            public boolean active() throws ReflectiveOperationException {
                return detached.getBoolean(null);
            }

            @Override
            public void turnOff() throws ReflectiveOperationException {
                detached.setBoolean(null, false);
            }
        };
    }

    // Freecam 与 Legacy Freecam（Fair Play）：同一个 net.xolt.freecam.Freecam，公开的 isEnabled() / disableNextTick()。
    private static Switch freecam(String label) throws ReflectiveOperationException {
        final Class<?> freecam = Class.forName("net.xolt.freecam.Freecam");
        final Method isEnabled = freecam.getMethod("isEnabled");
        final Method disableNextTick = freecam.getMethod("disableNextTick");
        return new Switch() {
            @Override
            public String label() {
                return label;
            }

            @Override
            public boolean active() throws ReflectiveOperationException {
                return (Boolean) isEnabled.invoke(null);
            }

            @Override
            public void turnOff() throws ReflectiveOperationException {
                disableNextTick.invoke(null);
            }
        };
    }

    // FreeCamMC：单例 FreeCam.instance，isEnabled() / disable()。
    private static Switch freeCamMc() throws ReflectiveOperationException {
        final Class<?> freeCam = Class.forName("com.kapiteon.freecam.FreeCam");
        final Field instance = freeCam.getField("instance");
        final Method isEnabled = freeCam.getMethod("isEnabled");
        final Method disable = freeCam.getMethod("disable");
        return new Switch() {
            @Override
            public String label() {
                return "FreeCamMC";
            }

            @Override
            public boolean active() throws ReflectiveOperationException {
                Object mod = instance.get(null);
                return mod != null && (Boolean) isEnabled.invoke(mod);
            }

            @Override
            public void turnOff() throws ReflectiveOperationException {
                disable.invoke(instance.get(null));
            }
        };
    }

    // Camera Tweaks：cameratweaks.Freecam 没有 enabled 字段，开着时 pos 非 null；disable() 是它按键关法调的那个。
    private static Switch cameraTweaks() throws ReflectiveOperationException {
        final Class<?> freecam = Class.forName("cameratweaks.Freecam");
        final Field pos = freecam.getField("pos");
        final Method disable = freecam.getMethod("disable");
        return new Switch() {
            @Override
            public String label() {
                return "Camera Tweaks 自由镜头";
            }

            @Override
            public boolean active() throws ReflectiveOperationException {
                return pos.get(null) != null;
            }

            @Override
            public void turnOff() throws ReflectiveOperationException {
                disable.invoke(null);
            }
        };
    }

    // Easy Freecam：FreecamController.isEnabled() 公开，关只有私有的 disable(Minecraft, boolean notify)。
    private static Switch easyFreecam() throws ReflectiveOperationException {
        final Class<?> controller = Class.forName("dev.elpu7.easyFreecam.client.FreecamController");
        final Method isEnabled = controller.getMethod("isEnabled");
        final Method disable = controller.getDeclaredMethod("disable", Minecraft.class, boolean.class);
        disable.setAccessible(true);
        return new Switch() {
            @Override
            public String label() {
                return "Easy Freecam";
            }

            @Override
            public boolean active() throws ReflectiveOperationException {
                return (Boolean) isEnabled.invoke(null);
            }

            @Override
            public void turnOff() throws ReflectiveOperationException {
                disable.invoke(null, Minecraft.getInstance(), true);
            }
        };
    }
}
