package cn.oleda.find.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * 2026-12-20 主人:「识别到灵魂出窍状态直接自动关闭灵魂出窍」,同日纠正时机:「在下单自动飞行后进入飞行流程前自动关闭
 * 灵魂出窍……要在黑幕完全不透明后自动关闭灵魂出窍」—— 用假开关验守卫的判定:关掉开着的,等它们真的关了才放行,
 * 关不掉的不把飞行卡死。真开关走反射,句柄是对着真实模组 jar 反编译核实的(见 {@link FreeCamGuard} 的类注释)。
 */
class FreeCamGuardTest {

    /** 假开关:开着 → 请它关 → 要么立刻关,要么赖着不关,要么在查询 / 关闭时抛异常。 */
    private static final class Fake implements FreeCamGuard.Switch {
        private final String name;
        private boolean on;
        private boolean stubborn;
        private boolean throwsOnProbe;
        private boolean throwsOnTurnOff;
        private int offCalls;
        private Fake(String name, boolean on) {
            this.name = name;
            this.on = on;
        }

        private Fake stubborn() {
            stubborn = true;
            return this;
        }

        private Fake throwingOnProbe() {
            throwsOnProbe = true;
            return this;
        }

        private Fake throwingOnTurnOff() {
            throwsOnTurnOff = true;
            return this;
        }

        @Override
        public String label() {
            return name;
        }

        @Override
        public boolean active() {
            if (throwsOnProbe) throw new IllegalStateException("probe " + name);
            return on;
        }

        @Override
        public void turnOff() {
            offCalls++;
            if (throwsOnTurnOff) throw new IllegalStateException("off " + name);
            if (!stubborn) on = false;
        }
    }

    private static Map<String, Long> fresh() {
        return new HashMap<>();
    }

    private static List<FreeCamGuard.Switch> list(FreeCamGuard.Switch... switches) {
        return new ArrayList<>(List.of(switches));
    }

    // ── 准备闸:黑幕不透明之后、飞行流程之前 ────────────────────────────────────

    @Test
    void theBarrierReleasesAtOnceWhenNothingIsOn() {
        // 玩家根本没开灵魂出窍:这一拍就放行,不多等,也不去碰任何模组。
        Fake tweakeroo = new Fake("Tweakeroo 自由视角", false);
        assertTrue(FreeCamGuard.release(list(tweakeroo), 1L, fresh()));
        assertEquals(0, tweakeroo.offCalls, "没开着的开关不能被调用");
        assertTrue(FreeCamGuard.release(list(), 1L, fresh()), "一个已知的模组都没装:直接放行");
    }

    @Test
    void theBarrierWaitsOneTickForASwitchThatTurnsOffOnTheSpot() {
        // Tweakeroo 的 setBooleanValue 立刻生效:请它关的这一拍先不放行,下一拍亲眼看到它关了才进飞行流程。
        Fake tweakeroo = new Fake("Tweakeroo 自由视角", true);
        List<FreeCamGuard.Switch> switches = list(tweakeroo);
        Map<String, Long> pending = fresh();

        assertFalse(FreeCamGuard.release(switches, 1L, pending), "请它关的这一拍不放行");
        assertEquals(1, tweakeroo.offCalls);
        assertTrue(FreeCamGuard.release(switches, 2L, pending), "下一拍看到它真的关了才放行");
        assertEquals(1, tweakeroo.offCalls, "关了以后不再重复调用");
    }

    @Test
    void theBarrierWaitsForADeferredSwitchUntilItReallyIsOff() {
        // Freecam 的 disableNextTick 要等它自己的 preTick 才收尾:这期间每一拍都不放行。
        Fake freecam = new Fake("Freecam", true).stubborn();
        List<FreeCamGuard.Switch> switches = list(freecam);
        Map<String, Long> pending = fresh();

        assertFalse(FreeCamGuard.release(switches, 10L, pending));
        assertFalse(FreeCamGuard.release(switches, 11L, pending));
        assertFalse(FreeCamGuard.release(switches, 12L, pending), "它还开着:流程还不能开始");
        assertEquals(3, freecam.offCalls, "每一拍都再请它关一次");

        freecam.on = false; // 它自己的 preTick 终于收尾了
        assertTrue(FreeCamGuard.release(switches, 13L, pending), "真的关了才放行");
        assertTrue(pending.isEmpty());
    }

    @Test
    void theBarrierGivesUpAfterTheLimitSoTheFlightIsNeverStuck() {
        // 关不掉的开关:最多等 5 秒,然后放行(并把这个开关移除),不能让一趟飞行卡在黑屏里。
        Fake stuck = new Fake("FreeCamMC", true).stubborn();
        List<FreeCamGuard.Switch> switches = list(stuck);
        Map<String, Long> pending = fresh();
        long first = 100L;

        assertFalse(FreeCamGuard.release(switches, first, pending));
        for (long tick = first + 1; tick < first + FreeCamGuard.GIVE_UP_TICKS; tick++) {
            assertFalse(FreeCamGuard.release(switches, tick, pending), "还没到期:继续等 (tick " + tick + ")");
        }
        assertTrue(FreeCamGuard.release(switches, first + FreeCamGuard.GIVE_UP_TICKS, pending), "到期:放行");
        assertTrue(switches.isEmpty(), "到期的开关移除,以后不再查");
        assertTrue(pending.isEmpty());
    }

    @Test
    void aNewFlightForgetsWhatThePreviousOneAsked() {
        // 上一趟请它关之后没等到结果就结束了:那个 5 秒期限不能算到这一趟头上,这一趟重新请、重新计时。
        Fake freecam = new Fake("Freecam", true).stubborn();
        List<FreeCamGuard.Switch> switches = list(freecam);
        Map<String, Long> pending = fresh();

        assertFalse(FreeCamGuard.release(switches, 1L, pending));
        assertEquals(Map.of("Freecam", 1L), pending);

        FreeCamGuard.forgetAsked(pending);
        assertTrue(pending.isEmpty(), "新的一趟开始:旧请求作废");

        assertFalse(FreeCamGuard.release(switches, 2L, pending), "这一趟重新请它关");
        assertEquals(Map.of("Freecam", 2L), pending, "期限从这一趟算起");
    }

    @Test
    void aBrokenSwitchDoesNotHoldTheBarrier() {
        // 关的时候炸了(Tweakeroo 回调里出异常那种):当作关不掉,放行;排在它后面的好开关照常处理。
        Fake broken = new Fake("回调会炸的", true).throwingOnTurnOff();
        Fake fine = new Fake("Easy Freecam", true);
        List<FreeCamGuard.Switch> switches = list(broken, fine);
        Map<String, Long> pending = fresh();

        assertFalse(FreeCamGuard.release(switches, 1L, pending), "好开关还没亲眼看到关");
        assertEquals(List.of(fine), switches, "坏的当场移除");
        assertTrue(FreeCamGuard.release(switches, 2L, pending), "坏的不拦流程");
    }

    @Test
    void severalSwitchesAtOnceAreAllClosedBeforeTheBarrierOpens() {
        Fake a = new Fake("Tweakeroo 自由视角", true);
        Fake b = new Fake("Camera Utils 分离镜头", true).stubborn();
        List<FreeCamGuard.Switch> switches = list(a, b);
        Map<String, Long> pending = fresh();

        assertFalse(FreeCamGuard.release(switches, 1L, pending));
        b.on = false; // 晚一拍的那个也关了
        assertTrue(FreeCamGuard.release(switches, 2L, pending), "两个都关了才放行");
        assertEquals(1, a.offCalls);
        assertEquals(1, b.offCalls);
    }

    // ── disableActive 本身 ─────────────────────────────────────────────────────

    @Test
    void anActiveSwitchIsTurnedOffAndReportedOnce() {
        Fake tweekeroo = new Fake("Tweakeroo 自由视角", true);
        List<FreeCamGuard.Switch> switches = list(tweekeroo);
        Map<String, Long> pending = fresh();

        List<String> first = FreeCamGuard.disableActive(switches, 1L, pending);
        assertEquals(List.of("Tweakeroo 自由视角"), first, "第一次请求就上报(日志每个功能只写这一条)");
        assertEquals(1, tweekeroo.offCalls, "请它关了一次");
        assertFalse(tweekeroo.on, "它自己立刻关了");

        assertTrue(FreeCamGuard.disableActive(switches, 2L, pending).isEmpty(), "已经关了,不再上报、不再请");
        assertEquals(1, tweekeroo.offCalls, "关了以后不再重复调用");
        assertTrue(pending.isEmpty(), "看到它真的关了,登记项清掉");
    }

    @Test
    void anInactiveSwitchIsNeverTouched() {
        Fake cameraUtils = new Fake("Camera Utils 分离镜头", false);
        List<FreeCamGuard.Switch> switches = list(cameraUtils);

        assertTrue(FreeCamGuard.disableActive(switches, 1L, fresh()).isEmpty());
        assertEquals(0, cameraUtils.offCalls, "没开着的开关不能被调用:有的模组重复调 disable 会有副作用");
        assertEquals(1, switches.size());
    }

    @Test
    void aDeferredSwitchIsAskedAgainEveryTickButReportedOnce() {
        // Freecam 的 disableNextTick 要等它自己的 preTick 才收尾:这期间每个 tick 再请一次,日志只写第一条。
        Fake freecam = new Fake("Freecam", true).stubborn();
        List<FreeCamGuard.Switch> switches = list(freecam);
        Map<String, Long> pending = fresh();

        assertEquals(List.of("Freecam"), FreeCamGuard.disableActive(switches, 10L, pending), "第一次:上报");
        assertTrue(FreeCamGuard.disableActive(switches, 11L, pending).isEmpty(), "第二个 tick:还在开着,不重复上报");
        assertTrue(FreeCamGuard.disableActive(switches, 12L, pending).isEmpty(), "第三个 tick:同上");
        assertEquals(3, freecam.offCalls, "每个 tick 都再请它关一次");
        assertEquals(1, switches.size(), "还没到放弃的时候,不移除");

        freecam.on = false; // 它自己的 preTick 终于收尾了
        assertTrue(FreeCamGuard.disableActive(switches, 13L, pending).isEmpty());
        assertEquals(3, freecam.offCalls, "关了以后不再请");
        assertTrue(pending.isEmpty(), "登记项清掉");
    }

    @Test
    void aSwitchThatStaysOnTooLongIsDropped() {
        Fake stuck = new Fake("FreeCamMC", true).stubborn();
        List<FreeCamGuard.Switch> switches = list(stuck);
        Map<String, Long> pending = fresh();

        FreeCamGuard.disableActive(switches, 100L, pending);
        int ticks = FreeCamGuard.GIVE_UP_TICKS - 1;
        FreeCamGuard.disableActive(switches, 100L + ticks, pending);
        assertEquals(2, stuck.offCalls, "还没过期限,照常再请");
        assertEquals(1, switches.size(), "还没过期限,不移除");

        assertTrue(FreeCamGuard.disableActive(switches, 100L + FreeCamGuard.GIVE_UP_TICKS, pending).isEmpty());
        assertTrue(switches.isEmpty(), "过了期限还开着:当作关不掉,移除");
        assertEquals(2, stuck.offCalls, "到期那一次不再调它");
        assertTrue(pending.isEmpty(), "登记项一并清掉");
    }

    @Test
    void aSwitchThatThrowsWhileProbingIsDroppedAndTheOthersAreStillHandled() {
        Fake broken = new Fake("坏掉的", false).throwingOnProbe();
        Fake fine = new Fake("Easy Freecam", true);
        // 坏的排在好的前面:它抛异常不能把后面的也带走
        List<FreeCamGuard.Switch> switches = list(broken, fine);

        List<String> turnedOff = FreeCamGuard.disableActive(switches, 1L, fresh());
        assertEquals(List.of("Easy Freecam"), turnedOff, "排在坏开关后面的照常处理");
        assertEquals(List.of(fine), switches, "坏的当场移除,下次不再查");

        broken.throwsOnProbe = false; // 就算它后来又「好了」,也已经不在名单里
        assertTrue(FreeCamGuard.disableActive(switches, 2L, fresh()).isEmpty());
        assertEquals(1, fine.offCalls);
    }

    @Test
    void aSwitchThatThrowsWhileTurningOffIsDropped() {
        // Tweakeroo 的 setBooleanValue 先把值写进去、再跑它自己的回调;回调要是抛了异常,这里要兜住并放弃这个开关。
        Fake throwing = new Fake("回调会炸的", true).throwingOnTurnOff();
        List<FreeCamGuard.Switch> switches = list(throwing);
        Map<String, Long> pending = fresh();

        assertTrue(FreeCamGuard.disableActive(switches, 1L, pending).isEmpty(), "关的时候抛了异常,不算「已请它关」");
        assertTrue(switches.isEmpty(), "移除");
        assertTrue(pending.isEmpty(), "不登记");

        FreeCamGuard.disableActive(switches, 2L, pending);
        assertEquals(1, throwing.offCalls, "以后不再调它");
    }

    @Test
    void aPendingEntryIsClearedWhenTheSwitchBreaksOnALaterTick() {
        // 第一次请它关时登记了,第二次它才抛异常 —— 登记项必须跟着清掉,不能留下垃圾。
        Fake freecam = new Fake("Freecam", true).stubborn();
        List<FreeCamGuard.Switch> switches = list(freecam);
        Map<String, Long> pending = fresh();
        FreeCamGuard.disableActive(switches, 1L, pending);
        assertEquals(Map.of("Freecam", 1L), pending, "第一次:登记");

        freecam.throwsOnTurnOff = true;
        FreeCamGuard.disableActive(switches, 2L, pending);
        assertTrue(switches.isEmpty(), "关闭时抛异常:移除");
        assertTrue(pending.isEmpty(), "关闭时抛异常:登记项要清掉");

        // 查询时抛异常同理
        Fake freeCamMc = new Fake("FreeCamMC", true).stubborn();
        switches.add(freeCamMc);
        FreeCamGuard.disableActive(switches, 10L, pending);
        assertEquals(Map.of("FreeCamMC", 10L), pending, "第一次:登记");
        freeCamMc.throwsOnProbe = true;
        FreeCamGuard.disableActive(switches, 11L, pending);
        assertTrue(switches.isEmpty(), "查询时抛异常:移除");
        assertTrue(pending.isEmpty(), "查询时抛异常:登记项要清掉");
    }

    @Test
    void aSwitchThatComesBackOnWhileWaitingIsTurnedOffAgain() {
        // 等待放行的这几拍里它又开着(比如那边的模组收尾时又把它打开):再请一次,并再留一条日志。
        Fake tweekeroo = new Fake("Tweakeroo 自由视角", true);
        List<FreeCamGuard.Switch> switches = list(tweekeroo);
        Map<String, Long> pending = fresh();

        assertEquals(List.of("Tweakeroo 自由视角"), FreeCamGuard.disableActive(switches, 1L, pending));
        FreeCamGuard.disableActive(switches, 2L, pending);
        tweekeroo.on = true; // 又开着了
        assertEquals(List.of("Tweakeroo 自由视角"), FreeCamGuard.disableActive(switches, 3L, pending), "再次上报、再次请它关");
        assertEquals(2, tweekeroo.offCalls);
    }

    @Test
    void anEmptyListAndTheGiveUpConstantAreSane() {
        assertTrue(FreeCamGuard.disableActive(new ArrayList<>(), 1L, fresh()).isEmpty());
        assertEquals(100, FreeCamGuard.GIVE_UP_TICKS, "5 秒(20 tick/秒):Freecam 的 disableNextTick 一个 tick 就收尾,这足够宽");
    }
}
