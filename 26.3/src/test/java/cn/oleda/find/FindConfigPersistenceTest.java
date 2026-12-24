package cn.oleda.find;

import cn.oleda.find.config.SettingModes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 设置持久化回环：改值 → save → 全新实例 load → 全字段一致（丢任何一个字段都是静默丢数据）。 */
class FindConfigPersistenceTest {

    @TempDir
    Path dir;

    private FindConfig configured() {
        FindConfig c = new FindConfig(dir);
        c.loadOfflinePackage = false;
        c.showConnectionLines = false;
        c.followProjectileTracking = true;
        c.lineWidth = 8.0f;
        c.lineSmoothing = 0.7f;
        c.temporaryLineDurationMs = 12000L;
        c.maxTemporaryLines = 16;
        c.fastArrivalEnabled = false;
        c.fastArrivalAutoSelect = false;
        c.fastArrivalApiUrl = "http://127.0.0.1:9999";
        c.fastArrivalToken = "tok-abc";
        c.fastArrivalKeyOwnerUuid = "uuid-owner-a";
        c.fastArrivalKeyOwnerName = "Alice";
        c.fastArrivalInterceptTp = true;
        c.fastArrivalAutoAccept = false;
        c.fastArrivalLocalRun = true;
        c.localFlightMode = SettingModes.FLIGHT_TRIDENT;
        c.localAutoRestock = false;
        c.localFullscreenProgress = true;   // Lite 固定：GTA 转场（整趟在遮罩后面）
        c.localTridentVisual = false;
        c.suppressTridentSoundsDuringFlight = false;
        c.flightVisualFirstUseNoticeShown = true;
        c.localWallpaperOnly = true;
        c.localTransitionCamera = true;
        c.localGtaCamera = true;
        c.localMaskDimLevel = 2;
        c.warehouseApiUrl = "http://127.0.0.1:9998";
        c.warehouseLoginPassword = "pw-secret";
        c.warehouseRequestTimeoutMs = 15000;
        c.warehousePollMs = 2000;
        c.riptideEmpoweredKeywords = "激流强化,赋能";
        c.phigrosModeGlideMs = 80;
        c.phigrosModeSwapPx = 240f;
        c.phigrosCardStepRows = 4.5f;
        c.masterOn = false;
        c.tweakerooFakeSneakGuard = false;
        c.developerMode = true;
        c.riptideFireworkEnabled = true;
        c.riptideFireworkFeatureEnabled = true;
        c.settingsHomeTab = "adv";
        c.maxPerType = 777;
        c.maxRadius = 12345;
        c.refreshDistance = 2048;
        c.setTarget(11, 22, 33, "测试目标", "wp-1", "结构|village", "overworld");
        c.tips.clear();
        c.tips.add("Tips:测试提示");
        c.enabledTypes.add("结构|village");
        c.enabledTypes.add("群系|crimson_forest");
        return c;
    }

    @Test
    void saveThenLoadRoundTripsEverySetting() {
        FindConfig a = configured();
        a.save();

        FindConfig b = new FindConfig(dir);
        b.load();

        assertEquals(a.loadOfflinePackage, b.loadOfflinePackage);
        assertEquals(a.showConnectionLines, b.showConnectionLines);
        assertEquals(a.followProjectileTracking, b.followProjectileTracking);
        assertEquals(a.lineWidth, b.lineWidth);
        assertEquals(a.lineSmoothing, b.lineSmoothing);
        assertEquals(a.temporaryLineDurationMs, b.temporaryLineDurationMs);
        assertEquals(a.maxTemporaryLines, b.maxTemporaryLines);
        assertEquals(a.fastArrivalEnabled, b.fastArrivalEnabled);
        assertEquals(a.fastArrivalApiUrl, b.fastArrivalApiUrl);
        assertEquals(a.fastArrivalToken, b.fastArrivalToken);
        assertEquals(a.fastArrivalKeyOwnerUuid, b.fastArrivalKeyOwnerUuid);
        assertEquals(a.fastArrivalKeyOwnerName, b.fastArrivalKeyOwnerName);
        assertEquals(a.fastArrivalInterceptTp, b.fastArrivalInterceptTp);
        assertEquals(a.fastArrivalAutoAccept, b.fastArrivalAutoAccept);
        assertEquals(a.fastArrivalLocalRun, b.fastArrivalLocalRun);
        assertEquals(a.riptideFireworkFeatureEnabled, b.riptideFireworkFeatureEnabled);
        assertEquals(a.localFlightMode, b.localFlightMode);
        assertEquals(a.localAutoRestock, b.localAutoRestock);
        assertEquals(a.localFullscreenProgress, b.localFullscreenProgress);
        assertEquals(a.localTridentVisual, b.localTridentVisual);
        assertEquals(a.suppressTridentSoundsDuringFlight, b.suppressTridentSoundsDuringFlight);
        assertEquals(a.flightVisualFirstUseNoticeShown, b.flightVisualFirstUseNoticeShown);
        assertEquals(a.localWallpaperOnly, b.localWallpaperOnly);
        assertEquals(a.localTransitionCamera, b.localTransitionCamera);
        assertEquals(a.localGtaCamera, b.localGtaCamera);
        assertEquals(a.localMaskDimLevel, b.localMaskDimLevel);
        assertEquals(a.warehouseApiUrl, b.warehouseApiUrl);
        assertEquals(a.warehouseLoginPassword, b.warehouseLoginPassword);
        assertEquals(a.warehouseRequestTimeoutMs, b.warehouseRequestTimeoutMs);
        assertEquals(a.warehousePollMs, b.warehousePollMs);
        assertEquals(a.riptideEmpoweredKeywords, b.riptideEmpoweredKeywords);
        assertEquals(a.phigrosModeGlideMs, b.phigrosModeGlideMs);
        assertEquals(a.phigrosModeSwapPx, b.phigrosModeSwapPx, 1e-4f);
        assertEquals(a.phigrosCardStepRows, b.phigrosCardStepRows, 1e-4f);
        assertEquals(a.masterOn, b.masterOn);
        assertEquals(a.tweakerooFakeSneakGuard, b.tweakerooFakeSneakGuard);
        assertEquals(a.developerMode, b.developerMode);
        assertEquals(a.riptideFireworkEnabled, b.riptideFireworkEnabled);
        assertEquals(a.settingsHomeTab, b.settingsHomeTab);
        assertEquals(a.maxPerType, b.maxPerType);
        assertEquals(a.maxRadius, b.maxRadius);
        assertEquals(a.refreshDistance, b.refreshDistance);
        assertTrue(b.hasTarget());
        assertEquals(11, b.targetX);
        assertEquals(22, b.targetY);
        assertEquals(33, b.targetZ);
        assertEquals("测试目标", b.targetName);
        assertEquals("wp-1", b.targetWaypointId);
        assertEquals("结构|village", b.targetTypeKey);
        assertEquals("overworld", b.targetDimension);
        assertEquals(List.of("Tips:测试提示"), b.tips);
        assertEquals(Set.of("结构|village", "群系|crimson_forest"), b.enabledTypes);
    }

    @Test
    void loadWithoutFileKeepsDefaultsExceptTheLitePolicy() {
        FindConfig b = new FindConfig(dir);
        b.load();
        assertTrue(b.loadOfflinePackage);
        assertTrue(b.tips.size() >= 1);
        assertFalse(b.hasTarget());
        // Lite：没有设置文件的首次启动也必须带上固定项（第一版在这里漏了）。
        assertFalse(b.fastArrivalEnabled, "首次启动 bot 飞行也是关的");
        assertTrue(b.fastArrivalLocalRun);
        assertEquals(SettingModes.FLIGHT_AUTO, b.localFlightMode);
        assertTrue(b.flightVisualConfigured);
    }

    @Test
    void clearTargetSurvivesPersistence() {
        FindConfig a = configured();
        a.clearTarget();
        a.save();
        FindConfig b = new FindConfig(dir);
        b.load();
        assertFalse(b.hasTarget());
    }

    @Test
    void theFullEditionSettingsFileIsNeitherReadNorWritten() throws Exception {
        // Lite 有自己的 settings-lite.json：正式版的 config/oleda/settings.json 既不读也不改。
        Path configDir = dir.resolve("config").resolve("oleda");
        java.nio.file.Files.createDirectories(configDir);
        String full = "{\"fastArrivalLocalRun\":false,\"tips\":[\"Tips:自定义\"]}";
        java.nio.file.Files.writeString(configDir.resolve("settings.json"), full,
                java.nio.charset.StandardCharsets.UTF_8);

        FindConfig config = new FindConfig(dir);
        config.load();
        assertTrue(java.nio.file.Files.notExists(config.settingsFile()), "读取不会顺手生成 Lite 的设置文件");

        assertEquals(FindConfig.builtInTips(), config.tips, "Lite 从自己的默认值起步");
        assertTrue(config.fastArrivalLocalRun);
        config.save();
        assertEquals(full, java.nio.file.Files.readString(configDir.resolve("settings.json")), "正式版的文件原样不动");
        assertTrue(java.nio.file.Files.exists(configDir.resolve("settings-lite.json")));
    }

    @Test
    void theOldXaeroFindDirectoryIsNotMigrated() throws Exception {
        // 〇.9.25 的旧目录 config/xaero-find/settings.json：Lite 不迁移。
        java.nio.file.Path legacyDir = dir.resolve("config").resolve("xaero-find");
        java.nio.file.Files.createDirectories(legacyDir);
        java.nio.file.Files.writeString(legacyDir.resolve("settings.json"),
                "{\"fastArrivalLocalRun\":true,\"tips\":[\"Tips:旧设置\"]}",
                java.nio.charset.StandardCharsets.UTF_8);
        FindConfig b = new FindConfig(dir);
        b.load();
        assertTrue(b.fastArrivalLocalRun);
        assertEquals(FindConfig.builtInTips(), b.tips, "旧设置不会被搬进 Lite");
        assertFalse(java.nio.file.Files.exists(b.settingsFile()), "读取不会顺手生成 Lite 的设置文件");
    }

    @Test
    void legacyFireworkPreferenceMigratesToFlightMode() throws Exception {
        Path file = new FindConfig(dir).settingsFile();
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file, "{\"localFireworkPreferred\":true}",
                java.nio.charset.StandardCharsets.UTF_8);
        FindConfig legacy = new FindConfig(dir);
        legacy.load();
        assertEquals(SettingModes.FLIGHT_FIREWORK, legacy.localFlightMode, "旧配置的烟花偏好迁成「烟花」档");

        java.nio.file.Files.writeString(file,
                "{\"localFlightMode\":1,\"localFireworkPreferred\":true}",
                java.nio.charset.StandardCharsets.UTF_8);
        FindConfig current = new FindConfig(dir);
        current.load();
        assertEquals(SettingModes.FLIGHT_TRIDENT, current.localFlightMode, "新键优先");
    }
}
