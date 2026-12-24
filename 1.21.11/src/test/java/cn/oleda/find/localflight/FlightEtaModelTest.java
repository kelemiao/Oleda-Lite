package cn.oleda.find.localflight;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static cn.oleda.find.localflight.FlightEtaModel.Stage.APPROACH;
import static cn.oleda.find.localflight.FlightEtaModel.Stage.ASCEND;
import static cn.oleda.find.localflight.FlightEtaModel.Stage.CRUISE;
import static cn.oleda.find.localflight.FlightEtaModel.Stage.DESCEND;
import static cn.oleda.find.localflight.FlightEtaModel.Stage.PRE_FLIGHT;
import static cn.oleda.find.localflight.FlightEtaModel.Stage.WALK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 飞行 ETA 统一模型的契约（2026-12-05）。数字全部取自本机遥测里那趟
 * 「直线 15244 格、总用时 84.7s（爬升 7.6 + 巡航 74.0 + 逼近 0.2 + 降落 3.0）」的真实航班。
 */
class FlightEtaModelTest {

    private static final FlightEtaModel.Coefficients MEASURED =
            new FlightEtaModel.Coefficients(206, 40000, 2.8, 7.6, 0.3, 2.7, 0.5, 40, 6);

    private static double inflight(FlightEtaModel.Stage stage, double stageElapsedS, double remainingM) {
        return FlightEtaModel.inflightSeconds(MEASURED, stage, stageElapsedS, 0, 0, remainingM,
                -1, -1, -1);
    }

    @Test
    void tripIsTheSumOfItsStages() {
        assertEquals(2.8 + 7.6 + (15244 - 40) / 206.0 + 0.3 + 2.7 + 0.5,
                FlightEtaModel.tripSeconds(15244, MEASURED), 1e-9);
    }

    @Test
    void beforeTakeoffTheEstimateAlreadyMatchesTheWholeFlight() {
        // 旧算法 = 15244 格 ÷ 4.3 m/s ≈ 59 分钟；现在起飞前给出的就是整趟估时。
        double eta = inflight(PRE_FLIGHT, 0, 15244);
        assertEquals(FlightEtaModel.tripSeconds(15244, MEASURED), eta, 1e-9);
        assertTrue(eta > 85 && eta < 95, "eta=" + eta);
        // 起飞前那 2.8s 走完 = 点火那一瞬：两段在时间上接得上（只差起飞前段 0.5s 的下限）
        double atIgnition = FlightEtaModel.inflightSeconds(MEASURED, PRE_FLIGHT, 0, 2.8, 0, 15244,
                -1, -1, -1);
        assertEquals(inflight(ASCEND, 0, 15244), atIgnition, 0.55, "起飞那一瞬连续");
    }

    @Test
    void preFlightTimeAlreadySpentIsTakenOffButNeverBelowTheWalkToTheSpot() {
        double full = inflight(PRE_FLIGHT, 0, 1000);
        double later = FlightEtaModel.inflightSeconds(MEASURED, PRE_FLIGHT, 0, 2.0, 0, 1000,
                -1, -1, -1);
        assertEquals(full - 2.0, later, 1e-9, "下单 2s 后，起飞前那段少 2s");
        double floor = FlightEtaModel.inflightSeconds(MEASURED, PRE_FLIGHT, 0, 2.8, 6, 1000,
                -1, -1, -1);
        assertEquals(full - 2.8 + 6, floor, 1e-9, "历史说起飞前已用完，但还要走 6s 才到起飞点");
    }

    @Test
    void stagesHandOverToEachOtherWithoutAJump() {
        // 每一段都留了 0.2~0.4s 的下限（还在段内就不显示 0），所以交接处最多差这一点点。
        // 爬升结束 = 巡航开始（剩余距离此时几乎没变）
        assertEquals(inflight(CRUISE, 0, 15244), inflight(ASCEND, 7.6, 15244), 0.35);
        // 巡航飞到头（剩余 = 巡航结束后顺带推进的 40 格）= 逼近开始
        assertEquals(inflight(APPROACH, 0, 40), inflight(CRUISE, 70, 40), 0.15);
        // 逼近结束 = 降落开始；降落结束只剩落地步行（+0.4s 下限）
        assertEquals(inflight(DESCEND, 0, 5), inflight(APPROACH, 0.3, 5), 0.25);
        assertEquals(0.4 + 0.5, inflight(DESCEND, 2.7, 5), 1e-9);
    }

    @Test
    void cruiseHandsOverFromHistoryToThisFlightsOwnSpeed() {
        double landing = 0.3 + 2.7 + 0.5;
        double historic = (15244 - 40) / 206.0 + landing;
        // 刚进巡航（1s）：本趟均速还没有发言权
        double early = FlightEtaModel.inflightSeconds(MEASURED, CRUISE, 1, 0, 0, 15244, -1, 100, 1);
        assertEquals(historic, early, 1e-9);
        // 这趟实际只有 100 m/s：3s 时一半一半，5s 后完全按本趟
        double half = FlightEtaModel.inflightSeconds(MEASURED, CRUISE, 3, 0, 0, 15244, -1, 300, 3);
        assertEquals(historic * 0.5 + ((15244 - 40) / 100.0 + landing) * 0.5, half, 1e-9);
        double late = FlightEtaModel.inflightSeconds(MEASURED, CRUISE, 5, 0, 0, 15244, -1, 500, 5);
        assertEquals((15244 - 40) / 100.0 + landing, late, 1e-9);
        assertTrue(late > early, "这趟比历史慢：估时应当上修而不是死守历史");
    }

    @Test
    void liveSpeedNeedsARealSample() {
        assertEquals(-1, FlightEtaModel.liveCruiseMps(20, 5), "推进太短");
        assertEquals(-1, FlightEtaModel.liveCruiseMps(500, 0.5), "时间太短");
        assertEquals(200, FlightEtaModel.liveCruiseMps(1000, 5), 1e-9);
    }

    @Test
    void walkAfterLandingUsesTheLandingSpotWhenItIsKnown() {
        double unknown = inflight(DESCEND, 0, 30);
        double known = FlightEtaModel.inflightSeconds(MEASURED, DESCEND, 0, 0, 0, 30, 43, -1, -1);
        assertEquals(2.7 + 0.5, unknown, 1e-9);
        assertEquals(2.7 + 43 / FlightEtaModel.WALK_MPS, known, 1e-9);
        assertEquals(30 / FlightEtaModel.WALK_MPS, inflight(WALK, 0, 30), 1e-9, "步行段按步行速度");
    }

    @Test
    void mergeWeightsSpeedByDistanceAndAgesWhatCameBefore() {
        FlightEtaHistory.Sample first = new FlightEtaHistory.Sample(3, 8, 60, 0.4, 2.6, 1, 12000, 40);
        FlightEtaModel.Coefficients one = FlightEtaModel.merge(null, first);
        assertEquals(200, one.cruiseMps(), 1e-9);
        assertEquals(1, one.flights());
        // 第二趟慢一些（同样里程 180 m/s）：旧里程 ×0.6 = 7200，新里程 12000 → 加权
        FlightEtaHistory.Sample second = new FlightEtaHistory.Sample(5, 7, 66.67, 0.2, 2.8, 0, 12000, 35);
        FlightEtaModel.Coefficients two = FlightEtaModel.merge(one, second);
        assertEquals((200 * 7200 + (12000 / 66.67) * 12000) / 19200, two.cruiseMps(), 1e-6);
        assertEquals(2, two.flights());
        assertEquals(3 * 0.7 + 5 * 0.3, two.preFlightS(), 1e-9);
        assertEquals(8 * 0.7 + 7 * 0.3, two.ascendS(), 1e-9);
        assertEquals(40 * 0.7 + 35 * 0.3, two.cruiseEndM(), 1e-9);
        assertEquals(19200, two.cruiseWeight(), 1e-6, "旧样本逐趟衰减，不让两趟各占一半");
        // 没有巡航段的短途：均速不动，只是计一趟
        FlightEtaModel.Coefficients three = FlightEtaModel.merge(two,
                new FlightEtaHistory.Sample(-1, 8.5, 1.2, 0.1, 2.5, 12, 150, -1));
        assertEquals(two.cruiseMps(), three.cruiseMps(), 1e-12);
        assertEquals(3, three.flights());
        assertEquals(two.preFlightS(), three.preFlightS(), 1e-12, "这一趟没记到起飞前：原样保留");
        assertEquals((1 * 0.7 + 0 * 0.3) * 0.7 + 12 * 0.3, three.walkS(), 1e-9);
    }

    @Test
    void aShortCruiseIsNotASpeedSample() {
        assertEquals(-1, new FlightEtaHistory.Sample(3, 8, 1.5, 0.4, 2.6, 1, 2500, 40).cruiseMps(),
                "巡航不到 2s");
        assertEquals(-1, new FlightEtaHistory.Sample(3, 8, 4, 0.4, 2.6, 1, 200, 40).cruiseMps(),
                "推进不到 300 格");
        assertEquals(205, new FlightEtaHistory.Sample(3, 8, 80, 0.4, 2.6, 1, 16400, 40).cruiseMps(), 1e-9);
    }

    @Test
    void unknownStagesAreFilledFromTheFallback() {
        FlightEtaModel.Coefficients fb = FlightEtaModel.fallback(FlightParams.defaults(), true);
        FlightEtaModel.Coefficients partial = FlightEtaModel.sanitize(
                new FlightEtaModel.Coefficients(210, 5000, -1, 9, -1, -1, -1, -1, 1));
        FlightEtaModel.Coefficients resolved = FlightEtaModel.resolve(partial, fb);
        assertEquals(210, resolved.cruiseMps(), 1e-9);
        assertEquals(9, resolved.ascendS(), 1e-9);
        assertEquals(fb.preFlightS(), resolved.preFlightS(), 1e-9);
        assertEquals(fb.walkS(), resolved.walkS(), 1e-9);
        assertFalse(fb.measured());
    }

    @Test
    void fallbackPrefersTheTuningTablesAssistTarget() {
        assertEquals(50, FlightEtaModel.fallback(FlightParams.defaults(), true).cruiseMps(), 1e-9);
        FlightParams tuned = FlightParams.fromJson(new JsonObject());
        tuned.cruiseAssistTarget = 10.5;
        assertEquals(210, FlightEtaModel.fallback(tuned, true).cruiseMps(), 1e-9);
        assertEquals(FlightEtaModel.FALLBACK_PRE_FLIGHT_S + FlightEtaModel.FALLBACK_ASCEND_S
                + FlightEtaModel.FALLBACK_APPROACH_S + FlightEtaModel.FALLBACK_DESCEND_S
                + FlightEtaModel.FALLBACK_WALK_S, FlightEtaModel.tripSeconds(0,
                FlightEtaModel.fallback(FlightParams.defaults(), true)), 1e-9);
    }

    @Test
    void smoothingFollowsTheModelQuicklyButKeepsSpeedBasedValuesFromJumping() {
        assertEquals(-1, FlightEtaModel.smooth(12, -1, false), 1e-9, "算不出就是算不出");
        assertEquals(87.2, FlightEtaModel.smooth(-1, 87.2, false), 1e-9, "首个样本直接取模型值,不从 0 慢慢滑");
        // 模型值(起飞前 / 爬升 / 巡航…):0.35 / tick —— 相位交接处 0.5s 的小台阶三四个 tick 就抹平
        assertEquals(87.2 + 0.5 * FlightEtaModel.ETA_SMOOTH, FlightEtaModel.smooth(87.2, 87.7, false), 1e-9);
        assertTrue(FlightEtaModel.ETA_SMOOTH > 0.3, "旧版的 0.02 + 2% 限幅正是「几十分钟才滑回来」的根源");
        // 步行 / 应急滑翔:原始值跟着速度抖,沿用旧的小幅限变(每 tick 最多 2%,至少 0.25s)
        assertEquals(20.4, FlightEtaModel.smooth(20, 26, true), 1e-9, "20s 的估时每 tick 最多变 0.4s");
        assertEquals(0.75, FlightEtaModel.smooth(1, 0.1, true), 1e-9, "再急也至少给 0.25s");
        assertEquals(87.2 + 0.5 * FlightEtaModel.ETA_SMOOTH, FlightEtaModel.smooth(87.2, 87.7, true), 1e-9,
                "台阶在限幅以内时与模型值一致");
    }
}
