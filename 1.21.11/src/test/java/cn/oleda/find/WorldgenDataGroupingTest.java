package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

class WorldgenDataGroupingTest {

	@Test
	void villageCategoryKeepsAllVariantsWhileSubtypeSelectsOnlyThatVariant() throws Exception {
		WorldgenData data = WorldgenData.load(writeWorldgen("""
				{"structures":[
					{"id":"minecraft:village_desert","set":"minecraft:villages","x":100,"y":64,"z":0},
					{"id":"minecraft:village_plains","set":"minecraft:villages","x":20,"y":64,"z":0},
					{"id":"minecraft:village_snowy","set":"minecraft:villages","x":50,"y":64,"z":0}
				]}
				"""), TestPackages.KEY);

		assertEquals(3, data.structuresOfSet("minecraft:villages").size());

		Method byId = WorldgenData.class.getDeclaredMethod("structuresOfId", String.class);
		@SuppressWarnings("unchecked")
		List<WorldgenData.StructRec> desert = (List<WorldgenData.StructRec>) byId.invoke(data, "minecraft:village_desert");
		assertEquals(1, desert.size());
		assertEquals(100, desert.getFirst().x());

		Method childIds = WorldgenData.class.getDeclaredMethod("childIdsOfSet", String.class);
		@SuppressWarnings("unchecked")
		List<String> children = (List<String>) childIds.invoke(data, "minecraft:villages");
		assertEquals(List.of("minecraft:village_desert", "minecraft:village_plains", "minecraft:village_snowy"), children);
	}

	@Test
	void catalogMergesVillageVariantsAcrossOriginalSets() throws Exception {
		WorldgenData data = WorldgenData.load(writeWorldgen("""
				{"structures":[
					{"id":"minecraft:village_desert","set":"minecraft:villages","x":100,"y":64,"z":0},
					{"id":"minecraft:village_plains","set":"minecraft:villages","x":20,"y":64,"z":0},
					{"id":"nova_structures:village_jungle","set":"nova_structures:villages_jungle","x":50,"y":64,"z":0},
					{"id":"nova_structures:village_swamp","set":"nova_structures:villages_swamp","x":60,"y":64,"z":0}
				]}
				"""), TestPackages.KEY);
		StructureNames names = namesOf("""
				{
				  "minecraft:villages":"村庄",
				  "minecraft:village_desert":"沙漠村庄",
				  "minecraft:village_plains":"平原村庄",
				  "nova_structures:villages_jungle":"丛林村庄",
				  "nova_structures:village_jungle":"丛林村庄",
				  "nova_structures:villages_swamp":"沼泽村庄",
				  "nova_structures:village_swamp":"沼泽村庄"
				}
				""");

		StructureCatalog catalog = StructureCatalog.build(data, names);
		StructureCatalog.Category village = catalog.resolveCategory("村庄");

		assertNotNull(village);
		assertEquals(List.of(
				"minecraft:village_desert",
				"minecraft:village_plains",
				"nova_structures:village_jungle",
				"nova_structures:village_swamp"), village.childIds());
		assertEquals("村庄", catalog.resolveCategory("cunz").displayName());
	}

	@Test
	void catalogUsesTheAuditedExportCategoryInsteadOfRawStructureSets() throws Exception {
		WorldgenData data = WorldgenData.load(writeWorldgen("""
				{"structures":[
					{"id":"nova_structures:cave_chamber","set":"nova_structures:small_cave_structures","x":100,"y":64,"z":0},
					{"id":"nova_structures:catacomb","set":"nova_structures:catacomb","x":50,"y":64,"z":0}
				],"catalog":{"categories":[
					{"scope":"结构","label":"地下结构","leafIds":["nova_structures:cave_chamber","nova_structures:catacomb"]}
				],"leaves":[
					{"scope":"结构","id":"nova_structures:cave_chamber","label":"洞室"},
					{"scope":"结构","id":"nova_structures:catacomb","label":"地下墓穴"}
				]}}
				"""), TestPackages.KEY);
		StructureNames names = namesOf("""
				{"nova_structures:cave_chamber":"洞室","nova_structures:catacomb":"地下墓穴"}
				""");

		StructureCatalog.Category underground = StructureCatalog.build(data, names).resolveCategory("地下结构");

		assertNotNull(underground);
		assertEquals(List.of("nova_structures:cave_chamber", "nova_structures:catacomb"), underground.childIds());
	}

	@Test
	void catalogFindsChineseCategoryByPinyinPrefix() throws Exception {
		WorldgenData data = WorldgenData.load(writeWorldgen("""
				{"structures":[
					{"id":"minecraft:village_desert","set":"minecraft:villages","x":100,"y":64,"z":0}
				]}
				"""), TestPackages.KEY);
		StructureNames names = namesOf("""
				{
				  "minecraft:villages":"村庄",
				  "minecraft:village_desert":"沙漠村庄"
				}
				""");

		StructureCatalog.Category village = StructureCatalog.build(data, names).resolveCategory("cunz");

		assertNotNull(village);
		assertEquals("村庄", village.displayName());
	}

	@Test
	void resolvesOnlyFinalLeavesForVisibleStructureMarkers() throws Exception {
		WorldgenData data = WorldgenData.load(writeWorldgen("""
				{"structures":[
					{"id":"minecraft:village_desert","set":"minecraft:villages","x":100,"y":64,"z":0},
					{"id":"minecraft:village_plains","set":"minecraft:villages","x":20,"y":64,"z":0}
				]}
				"""), TestPackages.KEY);
		StructureNames names = namesOf("""
				{"minecraft:villages":"村庄","minecraft:village_desert":"沙漠村庄","minecraft:village_plains":"平原村庄"}
				""");
		StructureCatalog catalog = StructureCatalog.build(data, names);

		assertEquals(null, catalog.resolveFinalLeaf("村庄", names));
		assertEquals("minecraft:village_desert", catalog.resolveFinalLeaf("村庄 沙漠村庄", names));
		assertEquals("minecraft:village_desert", catalog.resolveFinalLeaf("沙漠村庄", names));
	}

	@Test
	void showHideSuggestionsDoNotRepeatALeafWhoseCategoryHasTheSameName() throws Exception {
		WorldgenData data = WorldgenData.load(writeWorldgen("""
				{"structures":[
					{"id":"nova_structures:jungle_village","set":"nova_structures:jungle_villages","x":100,"y":64,"z":0}
				]}
				"""), TestPackages.KEY);
		StructureNames names = namesOf("""
				{"nova_structures:jungle_villages":"丛林村庄","nova_structures:jungle_village":"丛林村庄"}
				""");
		StructureCatalog catalog = StructureCatalog.build(data, names);

		assertEquals("nova_structures:jungle_village", catalog.resolveFinalLeaf("丛林村庄", names));
	}

	private static Path writeWorldgen(String json) throws Exception {
		String body = json.trim();
		String auditedV2 = "{\"format\":\"xaero-find-worldgen\",\"schemaVersion\":2,\"coverage\":{\"failed\":[]},"
				+ body.substring(1);
		return TestPackages.xfg(auditedV2);
	}

	private static StructureNames namesOf(String json) throws Exception {
		Path file = Files.createTempFile("oleda-names", ".json");
		Files.writeString(file, json);
		return StructureNames.load(file);
	}
}
