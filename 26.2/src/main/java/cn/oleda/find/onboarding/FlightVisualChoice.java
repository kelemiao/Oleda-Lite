package cn.oleda.find.onboarding;

import cn.oleda.find.FindConfig;

/**
 * Lite edition has a single flight visual, the GTA transition, so there is nothing to choose.
 * The enum stays for the one question other code still asks: is the visual settled?
 */
public enum FlightVisualChoice {
	GTA;

	/** True once the config was loaded: Lite forces the GTA visual and marks it configured. */
	public static boolean isConfigured(FindConfig config) {
		return config != null && config.flightVisualConfigured;
	}
}
