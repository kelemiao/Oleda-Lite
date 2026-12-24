package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Lite does not open bot flight (user, 2026-12-21: 「把mod内的bot飞行保留但禁用，先不进行开放」).
 * The settings that used to switch it back on are read, then overridden, then saved overridden.
 */
class AutomaticFlightServiceMigrationTest {
    @TempDir Path gameDir;

    private FindConfig load(String json) throws Exception {
        FindConfig config = new FindConfig(gameDir);
        Files.createDirectories(config.settingsFile().getParent());
        Files.writeString(config.settingsFile(), json);
        config.load();
        return config;
    }

    @Test
    void oldAutomaticSettingsCannotReopenBotFlight() throws Exception {
        FindConfig config = load("""
                {"fastArrivalEnabled":true,"fastArrivalLocalRun":false,"fastArrivalAutoSelect":true}
                """);
        assertFalse(config.fastArrivalEnabled, "Lite：bot 飞行固定关");
        assertFalse(config.fastArrivalAutoSelect, "没有订单会改由 bot 飞");
        assertTrue(config.fastArrivalLocalRun, "全部由本机飞");
        config.save();
        FindConfig reloaded = new FindConfig(gameDir);
        reloaded.load();
        assertFalse(reloaded.fastArrivalEnabled);
        assertFalse(reloaded.fastArrivalAutoSelect);
        assertTrue(reloaded.fastArrivalLocalRun);
    }

    @Test
    void settingsWithoutTheAutomaticFieldStayLocal() throws Exception {
        FindConfig config = load("""
                {"fastArrivalEnabled":true,"fastArrivalLocalRun":false}
                """);
        assertFalse(config.fastArrivalAutoSelect);
        assertFalse(config.fastArrivalEnabled);
        assertTrue(config.fastArrivalLocalRun);
    }

    @Test
    void aHandEditedFileCannotReopenBotFlightEither() throws Exception {
        FindConfig config = new FindConfig(gameDir);
        config.fastArrivalEnabled = true;
        config.fastArrivalAutoSelect = true;
        config.fastArrivalLocalRun = false;

        config.save();

        FindConfig reloaded = new FindConfig(gameDir);
        reloaded.load();
        assertFalse(reloaded.fastArrivalEnabled);
        assertFalse(reloaded.fastArrivalAutoSelect);
        assertTrue(reloaded.fastArrivalLocalRun);
    }
}
