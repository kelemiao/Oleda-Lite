package cn.oleda.find;

import cn.oleda.find.config.SettingModes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What Lite fixes on purpose, whatever an old settings file says: bot flight stays closed
 * (user, 2026-12-21: 「把mod内的bot飞行保留但禁用，先不进行开放」), the GTA transition is the
 * only flight visual, the firework feature ships switched off, and Lite keeps its own
 * settings file so it never writes those forced values into the full edition's file.
 */
class FindConfigLiteTest {
    @TempDir
    Path dir;

    @Test
    void fireworkFeatureShipsSwitchedOff() {
        FindConfig config = new FindConfig(dir);

        assertFalse(config.riptideFireworkFeatureEnabled, "the feature must be switched on by hand");
        config.load();
        assertFalse(config.riptideFireworkFeatureEnabled, "nothing in a first launch turns it on");
    }

    @Test
    void fireworkFeatureChoiceSurvivesSaveAndLoad() {
        FindConfig config = new FindConfig(dir);
        config.riptideFireworkFeatureEnabled = true;
        config.save();

        FindConfig reloaded = new FindConfig(dir);
        assertFalse(reloaded.riptideFireworkFeatureEnabled, "a fresh instance still starts switched off");
        reloaded.load();
        assertTrue(reloaded.riptideFireworkFeatureEnabled, "the choice made with /xfind 设置 must persist");

        reloaded.riptideFireworkFeatureEnabled = false;
        reloaded.save();
        FindConfig off = new FindConfig(dir);
        off.load();
        assertFalse(off.riptideFireworkFeatureEnabled);
    }

    @Test
    void aSettingsFileWithoutTheNewKeyKeepsTheFeatureOff() throws Exception {
        FindConfig config = new FindConfig(dir);
        config.save();
        String json = Files.readString(config.settingsFile());
        assertTrue(json.contains("\"riptideFireworkFeatureEnabled\""), "the choice must be written to the file");

        // What a settings file looked like before the switch existed.
        Files.writeString(config.settingsFile(), "{\"followProjectileTracking\":true}");
        FindConfig reloaded = new FindConfig(dir);
        reloaded.load();

        assertTrue(reloaded.followProjectileTracking, "fixture: the file was read");
        assertFalse(reloaded.riptideFireworkFeatureEnabled, "files from before the switch existed stay off");
    }

    @Test
    void botFlightStaysClosedWhateverTheFileSays() {
        FindConfig config = new FindConfig(dir);
        config.fastArrivalEnabled = true;
        config.fastArrivalAutoSelect = true;
        config.fastArrivalLocalRun = false;
        config.localFlightMode = SettingModes.FLIGHT_FIREWORK;

        config.normalizeFastArrival();

        assertFalse(config.fastArrivalEnabled, "the bot flight service switch is fixed off");
        assertFalse(config.fastArrivalAutoSelect, "no order may fall back to a bot");
        assertTrue(config.fastArrivalLocalRun, "every order is flown locally");
        assertEquals(SettingModes.FLIGHT_FIREWORK, config.localFlightMode,
                "the Lite bot policy must not override the player's flight mode");
    }

    @Test
    void theGtaTransitionIsTheOnlyFlightVisual() {
        FindConfig config = new FindConfig(dir);
        config.localFullscreenProgress = false;
        config.localTransitionCamera = false;
        config.localGtaCamera = false;
        config.waypointFlightFullscreen = true;
        config.flightVisualConfigured = false;
        config.flightVisualFirstUseNoticeShown = false;

        config.normalizeFastArrival();

        assertTrue(config.localFullscreenProgress, "the whole transition runs behind the mask");
        assertTrue(config.localTransitionCamera);
        assertTrue(config.localGtaCamera);
        assertFalse(config.waypointFlightFullscreen, "the point-flight visual is not offered");
        assertTrue(config.flightVisualConfigured, "nothing may wait for a visual to be chosen");
        assertTrue(config.flightVisualFirstUseNoticeShown, "and no first-use notice may pop up");
    }

    @Test
    void liteKeepsItsOwnSettingsFile() throws Exception {
        FindConfig config = new FindConfig(dir);
        Path file = config.settingsFile();
        assertEquals("settings-lite.json", file.getFileName().toString());
        Path full = file.resolveSibling("settings.json");
        assertFalse(Files.exists(full), "the full edition's file is not touched");

        config.save();

        assertTrue(Files.exists(file));
        assertFalse(Files.exists(full), "saving Lite settings must not create settings.json");
    }
}
