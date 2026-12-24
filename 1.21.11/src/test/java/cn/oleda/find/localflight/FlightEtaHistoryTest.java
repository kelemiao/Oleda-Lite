package cn.oleda.find.localflight;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ETA 历史的分档与取值（纯函数部分；读一个目录的流程用临时目录测，游戏目录 / 后台线程不在这里测）。
 *
 * <p>「同款调参」是主人给的前提：调参变了就是另一档，互不污染；旧遥测没有调参签名，
 * 只能当同模式的先验，本档一有样本就让位。
 */
class FlightEtaHistoryTest {

    private static FlightParams tuned(double assistTarget) {
        FlightParams par = FlightParams.fromJson(new JsonObject());
        par.cruiseAssistTarget = assistTarget;
        return par;
    }

    @Test
    void tuningSignatureChangesWheneverAnyParameterChanges() {
        FlightParams defaults = FlightParams.defaults();
        String a = FlightEtaHistory.paramsSignature(defaults);
        assertEquals(a, FlightEtaHistory.paramsSignature(defaults), "同一份调参签名稳定");
        assertNotEquals(a, FlightEtaHistory.paramsSignature(tuned(10.5)), "补速目标变了就是另一档");
        FlightParams other = FlightParams.fromJson(new JsonObject());
        other.kickCoastMs = 900;
        assertNotEquals(a, FlightEtaHistory.paramsSignature(other), "任何一个字段都算调参");
        assertEquals(a, FlightEtaHistory.paramsSignature(null), "没给调参表 = 内置那份");
    }

    @Test
    void keySeparatesServerModeAndTuning() {
        String base = FlightEtaHistory.tuningKey(FlightParams.defaults(), true, "mc.example.cn");
        assertEquals(base, FlightEtaHistory.tuningKey(FlightParams.defaults(), true, "mc.example.cn"));
        assertNotEquals(base, FlightEtaHistory.tuningKey(FlightParams.defaults(), false, "mc.example.cn"), "模式");
        assertNotEquals(base, FlightEtaHistory.tuningKey(FlightParams.defaults(), true, "other.cn"), "服务器");
        assertNotEquals(base, FlightEtaHistory.tuningKey(tuned(3), true, "mc.example.cn"), "调参");
        assertTrue(base.startsWith("mc.example.cn|riptide|"));
        assertEquals("legacy|riptide", FlightEtaHistory.legacyKey(true));
    }

    @Test
    void resolvePrefersThisTuningThenTheLegacyPriorThenTheFallback() {
        FlightEtaModel.Coefficients fallback = FlightEtaModel.fallback(FlightParams.defaults(), true);
        FlightEtaModel.Coefficients legacy = FlightEtaModel.sanitize(
                new FlightEtaModel.Coefficients(206, 30000, -1, 7.7, 0.4, 2.6, 0.4, -1, 5));
        FlightEtaModel.Coefficients exact = FlightEtaModel.sanitize(
                new FlightEtaModel.Coefficients(180, 8000, 4, 8, 0.3, 2.9, 1, 40, 2));
        String key = FlightEtaHistory.tuningKey(FlightParams.defaults(), true, "srv");
        String legacyKey = FlightEtaHistory.legacyKey(true);

        assertEquals(fallback, FlightEtaHistory.resolve(Map.of(), key, legacyKey, fallback), "什么都没有");

        FlightEtaModel.Coefficients fromLegacy = FlightEtaHistory.resolve(
                Map.of(legacyKey, legacy), key, legacyKey, fallback);
        assertEquals(206, fromLegacy.cruiseMps(), 1e-9);
        assertEquals(fallback.preFlightS(), fromLegacy.preFlightS(), 1e-9, "旧遥测没有起飞前：用兜底补");
        assertEquals(0.4, fromLegacy.walkS(), 1e-9, "旧遥测量到的落地步行照用");

        FlightEtaModel.Coefficients fromExact = FlightEtaHistory.resolve(
                Map.of(legacyKey, legacy, key, exact), key, legacyKey, fallback);
        assertEquals(180, fromExact.cruiseMps(), 1e-9, "本档有样本就不再看旧遥测");
        assertEquals(4, fromExact.preFlightS(), 1e-9);
    }

    @Test
    void anArrivalCreatesItsOwnProfileAndSeedsItFromTheLegacyPrior() {
        String key = FlightEtaHistory.tuningKey(FlightParams.defaults(), true, "srv");
        String legacyKey = FlightEtaHistory.legacyKey(true);
        String other = FlightEtaHistory.tuningKey(tuned(1), true, "srv");
        FlightEtaModel.Coefficients legacy = FlightEtaModel.sanitize(
                new FlightEtaModel.Coefficients(206, 30000, -1, 7.7, 0.4, 2.6, 0.4, -1, 5));
        Map<String, FlightEtaModel.Coefficients> start = Map.of(legacyKey, legacy, other,
                FlightEtaModel.sanitize(new FlightEtaModel.Coefficients(99, 1, -1, -1, -1, -1, -1, -1, 1)));

        FlightEtaHistory.Sample slow = new FlightEtaHistory.Sample(6, 9, 50, 0.4, 3, 2, 5000, 45);
        Map<String, FlightEtaModel.Coefficients> after = FlightEtaHistory.updated(start, true,
                FlightParams.defaults(), "srv", slow);

        assertEquals(start.get(other), after.get(other), "别的调参档原样不动");
        assertEquals(legacy, after.get(legacyKey), "旧遥测先验本身不被改写");
        assertTrue(after.containsKey(key));
        FlightEtaModel.Coefficients made = after.get(key);
        assertTrue(measured(after, key));
        // 均速：先验 206（里程 ×0.35 = 10500，再按趟衰减 ×0.6）与本趟 100 m/s（5000 格）加权
        assertEquals((206 * 6300 + 100 * 5000) / 11300.0, made.cruiseMps(), 1e-6);
        assertEquals(6, made.preFlightS(), 1e-9, "先验没有起飞前：这一趟的值直接成为它");
        assertEquals(7.7 * 0.7 + 9 * 0.3, made.ascendS(), 1e-9, "先验的爬升耗时打底，再并入本趟");
        assertEquals(3, made.flights(), "先验折算的 2 趟 + 本趟");
    }

    private static boolean measured(Map<String, FlightEtaModel.Coefficients> all, String key) {
        return all.get(key) != null && all.get(key).measured();
    }

    @Test
    void legacyTelemetryFoldsIntoOnePriorPerMode() {
        JsonObject phases = JsonParser.parseString(
                "{\"ascend\":7.6,\"cruise\":74.0,\"approach\":0.2,\"descend\":3.0,\"walk_to_target\":0.1}")
                .getAsJsonObject();
        JsonObject phases2 = JsonParser.parseString(
                "{\"ascend\":8.2,\"cruise\":79.5,\"approach\":0.6,\"descend\":3.0}")
                .getAsJsonObject();
        Map<String, FlightEtaModel.Coefficients> folded = FlightEtaHistory.foldLegacy(
                List.of(new FlightEtaHistory.LegacyFlight(true, 15244, phases),
                        new FlightEtaHistory.LegacyFlight(true, 17446, phases2)),
                Map.of());
        FlightEtaModel.Coefficients prior = folded.get(FlightEtaHistory.legacyKey(true));
        assertEquals(2, prior.flights());
        // 巡航均速按里程加权（旧样本 ×0.6）：(15164/74 ×0.6 + 17366/79.5) / (0.6 + 1) 的里程加权
        double first = (15244 - 80) / 74.0, second = (17446 - 80) / 79.5;
        assertEquals((first * 15164 * 0.6 + second * 17366) / (15164 * 0.6 + 17366), prior.cruiseMps(), 1e-6);
        assertEquals(7.6 * 0.7 + 8.2 * 0.3, prior.ascendS(), 1e-9);
        assertEquals(0.1, prior.walkS(), 1e-9, "第二趟没有步行段：保留第一趟的");
        assertEquals(-1, prior.preFlightS(), "旧遥测不知道起飞前多久");
        assertFalse(folded.containsKey(FlightEtaHistory.legacyKey(false)), "没有烟花航班就没有烟花先验");
    }

    @Test
    void foldKeepsAnExistingLegacyPriorAndNeverReturnsNull() {
        Map<String, FlightEtaModel.Coefficients> empty = FlightEtaHistory.foldLegacy(List.of(), Map.of());
        assertTrue(empty.isEmpty());
        Map<String, FlightEtaModel.Coefficients> kept = FlightEtaHistory.foldLegacy(
                List.of(new FlightEtaHistory.LegacyFlight(true, 900, new JsonObject())),
                Map.of(FlightEtaHistory.legacyKey(true), FlightEtaModel.sanitize(
                        new FlightEtaModel.Coefficients(150, 10, -1, -1, -1, -1, -1, -1, 3))));
        assertEquals(150, kept.get(FlightEtaHistory.legacyKey(true)).cruiseMps(), 1e-9);
    }

    @Test
    void malformedTelemetryLinesAreIgnored() {
        JsonObject junk = JsonParser.parseString("{\"cruise\":\"fast\",\"ascend\":null}").getAsJsonObject();
        FlightEtaHistory.Sample sample = new FlightEtaHistory.LegacyFlight(true, 2000, junk).sample();
        assertEquals(-1, sample.cruiseS(), 1e-9);
        assertEquals(-1, sample.ascendS(), 1e-9);
        assertEquals(-1, sample.cruiseM(), 1e-9, "巡航时长未知就不算均速");
        assertEquals(-1, new FlightEtaHistory.LegacyFlight(true, 2000, null).sample().descendS(), 1e-9);
    }

    @Test
    void firstRunHasNoHistoryFileYetSoTheOldTelemetryIsStillImported(@TempDir Path dir) throws Exception {
        // 升级后的第一次运行:历史文件还不存在。旧遥测必须照样导入,否则头一趟只能用兜底
        // (2026-12-06 修:读文件和导入原来在同一个 try 里,文件不存在时导入被整段跳过)。
        write(dir.resolve("flight-telemetry.jsonl"),
                "{\"f\":\"a1\",\"ev\":\"flight_start\",\"mode\":\"riptide\"}",
                "{\"f\":\"a1\",\"ev\":\"flight_end\",\"outcome\":\"ARRIVED\",\"dist\":15244,"
                        + "\"phase_s\":{\"ascend\":7.6,\"cruise\":74.0,\"approach\":0.2,\"descend\":3.0}}");
        FlightEtaHistory.Loaded first = FlightEtaHistory.loadDir(dir);
        assertTrue(first.imported(), "第一次运行:导入之后要把「已导入」标记写回文件");
        assertEquals((15244 - 80) / 74.0, first.profiles()
                .get(FlightEtaHistory.legacyKey(true)).cruiseMps(), 1e-9);
    }

    @Test
    void onceTheImportIsWrittenDownItIsNotDoneAgain(@TempDir Path dir) throws Exception {
        write(dir.resolve("flight-telemetry.jsonl"),
                "{\"f\":\"a1\",\"ev\":\"flight_start\",\"mode\":\"riptide\"}",
                "{\"f\":\"a1\",\"ev\":\"flight_end\",\"outcome\":\"ARRIVED\",\"dist\":15244,"
                        + "\"phase_s\":{\"cruise\":74.0}}");
        write(dir.resolve("flight-eta-history.json"),
                "{\"version\":1,\"legacyImported\":true,\"profiles\":{\"srv|riptide|abc\":{\"cruiseMps\":190,"
                        + "\"cruiseWeight\":9000,\"preFlightS\":4,\"ascendS\":8,\"approachS\":0.3,"
                        + "\"descendS\":2.5,\"walkS\":1,\"cruiseEndM\":40,\"flights\":3}}}");
        FlightEtaHistory.Loaded again = FlightEtaHistory.loadDir(dir);
        assertFalse(again.imported(), "文件里说了已导入:不再读旧遥测");
        assertEquals(190, again.profiles().get("srv|riptide|abc").cruiseMps(), 1e-9, "本档历史原样读回");
        assertFalse(again.profiles().containsKey(FlightEtaHistory.legacyKey(true)), "旧遥测不该被并进来");
    }

    @Test
    void anUnreadableHistoryFileStartsOverWithoutSkippingTheImport(@TempDir Path dir) throws Exception {
        write(dir.resolve("flight-telemetry.jsonl"),
                "{\"f\":\"a1\",\"ev\":\"flight_start\",\"mode\":\"riptide\"}",
                "{\"f\":\"a1\",\"ev\":\"flight_end\",\"outcome\":\"ARRIVED\",\"dist\":15244,"
                        + "\"phase_s\":{\"cruise\":74.0}}");
        write(dir.resolve("flight-eta-history.json"), "{\"version\":1,\"profiles\":{\"legacy|riptide\":");
        FlightEtaHistory.Loaded repaired = FlightEtaHistory.loadDir(dir);
        assertTrue(repaired.imported(), "坏文件读不出「已导入」标记:重新导入,下一次到达会写一份好的");
        assertEquals(1, repaired.profiles().size());
    }

    private static void write(Path file, String... lines) throws Exception {
        Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }
}
