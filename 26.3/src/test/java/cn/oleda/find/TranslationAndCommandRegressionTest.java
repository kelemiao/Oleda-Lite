package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;

class TranslationAndCommandRegressionTest {

	@Test
	void malformedTranslationFileFallsBackWithoutAbortingLoading() throws Exception {
		Path file = Files.createTempFile("oleda-invalid-names", ".json");
		Files.writeString(file, "{");

		StructureNames names = assertDoesNotThrow(() -> StructureNames.load(file));

		assertEquals("trial_chambers", names.display("minecraft:trial_chambers"));
	}

	@Test
	void rootCommandSurfaceMatchesDocumentedTree() {
		assertEquals(List.of("标记", "快速到达", "查找", "隐藏标记", "设置"), FindCommands.rootLabels());
	}

	@Test
	void bundledLocalizationsContainOnlyActiveClientKeys() throws Exception {
		Set<String> expected = Set.of("gui.oleda.void.hint", "key.categories.oleda.main",
				"key.oleda.local_flight_abort",
				"key.oleda.phigros_menu", "key.oleda.realtime_scan", "key.oleda.settings",
				"key.oleda.riptide_firework",
				"message.oleda.riptide_firework.off", "message.oleda.riptide_firework.on");
		assertEquals(expected, localizationKeys("en_us"));
		assertEquals(Set.of("gui.oleda.void.hint", "key.categories.oleda.main",
				"key.keyboard.grave.accent", "key.oleda.local_flight_abort",
				"key.oleda.phigros_menu", "key.oleda.realtime_scan",
				"key.oleda.settings", "key.oleda.riptide_firework",
				"message.oleda.riptide_firework.off", "message.oleda.riptide_firework.on"),
				localizationKeys("zh_cn"));
	}

	private static Set<String> localizationKeys(String locale) throws Exception {
		String path = "/assets/oleda/lang/" + locale + ".json";
		try (var input = TranslationAndCommandRegressionTest.class.getResourceAsStream(path)) {
			JsonObject translations = JsonParser.parseReader(
					new java.io.InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
			return translations.keySet();
		}
	}

	@Test
	void structureListEntryUsesOnlyTheChineseDisplayName() throws Exception {
		Method method = FindCommands.class.getDeclaredMethod("formatListEntry", boolean.class, String.class, int.class);
		String text = (String) method.invoke(null, true, "远古城市", 24);

		assertEquals("[✓] 远古城市 x24", text);
		assertFalse(text.contains("minecraft:"));
	}

	@Test
	void suggestionsExposeChineseLabelsWithoutRawIds() throws Exception {
		Method method = FindCommands.class.getDeclaredMethod("suggestionLabel", String.class, StructureNames.class);
		Path file = Files.createTempFile("names", ".json");
		Files.writeString(file, "{\"minecraft:ancient_cities\":\"远古城市\"}");
		StructureNames names = StructureNames.load(file);
		assertEquals("远古城市", method.invoke(null, "minecraft:ancient_cities", names));
	}

	@Test
	void biomeResultTextDoesNotExposeRawMinecraftIds() {
		String text = FindCommands.biomeResultText(12, -8, "下界荒地", true);

		assertEquals("§e(12, -8) 群系: §a下界荒地§r §7[地狱]", text);
		assertFalse(text.contains("minecraft:"));
	}

	@Test
	void targetWaypointIdsAreStableAndCoordinateSpecific() throws Exception {
		Method method = FindCommands.class.getDeclaredMethod("targetWaypointId", int.class, int.class, int.class);
		assertEquals("target#1@100,200", method.invoke(null, 1, 100, 200));
		assertEquals("target#2@100,200", method.invoke(null, 2, 100, 200));
	}
}
