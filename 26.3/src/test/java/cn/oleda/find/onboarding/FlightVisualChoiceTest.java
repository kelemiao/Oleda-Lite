package cn.oleda.find.onboarding;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import cn.oleda.find.FindConfig;

/** Lite has one flight visual (GTA); nothing may wait for a choice or bring the other one back. */
class FlightVisualChoiceTest {

	@TempDir
	Path gameDir;

	@Test
	void aFreshInstallIsAlreadyOnTheGtaVisual() {
		FindConfig config = new FindConfig(gameDir);
		config.load();

		assertTrue(FlightVisualChoice.isConfigured(config), "no prompt may wait for a visual to be chosen");
		assertTrue(config.localFullscreenProgress);
		assertTrue(config.localTransitionCamera);
		assertTrue(config.localGtaCamera);
		assertFalse(config.waypointFlightFullscreen);
	}

	@Test
	void whateverAnOldFileSaysLoadingGivesTheGtaVisual() throws Exception {
		FindConfig original = new FindConfig(gameDir);
		Files.createDirectories(original.settingsFile().getParent());
		Files.writeString(original.settingsFile(), """
				{"localTransitionCamera":false,"localGtaCamera":false,"waypointFlightFullscreen":true,
				 "flightVisualConfigured":false}
				""");

		FindConfig reloaded = new FindConfig(gameDir);
		reloaded.load();

		assertTrue(FlightVisualChoice.isConfigured(reloaded));
		assertTrue(reloaded.localFullscreenProgress);
		assertTrue(reloaded.localTransitionCamera);
		assertTrue(reloaded.localGtaCamera);
		assertFalse(reloaded.waypointFlightFullscreen);
	}

	@Test
	void isConfiguredToleratesAMissingConfig() {
		assertFalse(FlightVisualChoice.isConfigured(null));
	}
}
