package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashSet;
import java.util.Set;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarkerTypeKeyTest {
	@TempDir
	Path gameDir;

	@Test
	void structureVisibilityMigratesAndRemovesLegacyBareIds() {
		Set<String> enabled = new LinkedHashSet<>();
		enabled.add("minecraft:village_desert");

		MarkerService.updateEnabledTypes(enabled, "结构|minecraft:village_desert", false);
		assertEquals(Set.of(), enabled);

		MarkerService.updateEnabledTypes(enabled, "结构|minecraft:village_desert", true);
		assertEquals(Set.of("结构|minecraft:village_desert"), enabled);
	}

	@Test
	void listStateRecognizesTypedVisibilityKeys() {
		FindConfig config = new FindConfig(gameDir);
		config.enabledTypes.add("结构|minecraft:village_desert");

		assertEquals(true, config.isTypeEnabled("minecraft:village_desert"));
	}

	@Test
	void overworldStructureBucketsAreNeverRenderedInTheNether() {
		assertEquals(false, MarkerService.supportedInDimension("结构|minecraft:village_desert", true));
		assertEquals(true, MarkerService.supportedInDimension("结构|minecraft:village_desert", false));
		assertEquals(true, MarkerService.supportedInDimension("群系|minecraft:warped_forest", true));
	}

	@Test
	void immediateCommandsRejectStructuresButKeepBiomesInTheNether() {
		assertEquals(false, FindCommands.supportedInDimension(CommandTargets.Scope.STRUCTURE, true));
		assertEquals(true, FindCommands.supportedInDimension(CommandTargets.Scope.BIOME, true));
		assertEquals(true, FindCommands.supportedInDimension(CommandTargets.Scope.STRUCTURE, false));
	}
}
