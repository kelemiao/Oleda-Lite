package cn.oleda.find.onboarding;

import static org.junit.jupiter.api.Assertions.*;
import cn.oleda.find.FindConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Lite has one flight visual: a file saved by the full edition cannot bring the other one back. */
class FlightVisualChoiceContractTest {
    @TempDir Path tempDir;

    @Test void whateverTheFileSaysLiteFliesTheGtaTransition() throws Exception {
        FindConfig config = new FindConfig(tempDir);
        Files.createDirectories(config.settingsFile().getParent());
        Files.writeString(config.settingsFile(),
                "{\"flightVisualConfigured\":true,\"localTransitionCamera\":false,\"localGtaCamera\":false,"
                        + "\"waypointFlightFullscreen\":true}");
        config.load();
        assertTrue(FlightVisualChoice.isConfigured(config));
        assertTrue(config.localTransitionCamera);
        assertTrue(config.localGtaCamera);
        assertFalse(config.waypointFlightFullscreen);
    }
}
