package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class CommandTargetsTest {

	@Test
	void exposesScopesCategoriesAndLeavesInSeparateChineseSteps() throws Exception {
		WorldgenData data = WorldgenData.load(worldgen("""
				{"structures":[
					{"id":"minecraft:village_desert","set":"minecraft:villages","x":0,"y":64,"z":0},
					{"id":"nova_structures:village_jungle","set":"nova_structures:villages_jungle","x":0,"y":64,"z":0}
				],"catalog":{"categories":[
					{"scope":"结构","label":"村庄","leafIds":["minecraft:village_desert","nova_structures:village_jungle"]},
					{"scope":"群系","label":"平原","leafIds":["minecraft:plains"]},
					{"scope":"群系","label":"河流","leafIds":["minecraft:river","minecraft:frozen_river"]}
				],"leaves":[]}}
				"""), TestPackages.KEY);
		StructureNames structures = names("{\"minecraft:village_desert\":\"沙漠村庄\",\"nova_structures:village_jungle\":\"丛林村庄\"}");
		StructureNames biomes = names("{\"minecraft:plains\":\"平原\",\"minecraft:river\":\"河流\",\"minecraft:frozen_river\":\"冻河\"}");
		CommandTargets targets = CommandTargets.build(data, StructureCatalog.build(data, structures), structures, biomes);

		assertEquals(List.of("结构", "群系"), targets.suggestions(""));
		assertEquals(List.of("村庄", "沙漠村庄", "丛林村庄"), targets.suggestions("cz"));
		assertEquals(List.of("结构"), targets.suggestions("结构"));
		assertEquals(List.of("村庄"), targets.suggestions("结构 "));
		assertEquals(List.of("村庄"), targets.suggestions("结构 村庄"));
		assertEquals(List.of("沙漠村庄", "丛林村庄"), targets.suggestions("结构 村庄 "));
		assertEquals(List.of("河流"), targets.suggestions("群系 河流"));
		assertEquals(List.of(), targets.suggestions("群系 河流 "));
		assertEquals(List.of("河流", "冻河"), targets.suggestions("群系 河"));
		assertEquals(0, targets.replacementStart("cz"));
		assertEquals(3, targets.replacementStart("结构 村"));
		assertEquals(6, targets.replacementStart("结构 村庄 "));
		assertNull(targets.resolve("结构 村庄").leafId());
		assertEquals("nova_structures:village_jungle", targets.resolve("结构 村庄 丛林村庄").leafId());
		assertEquals("minecraft:river", targets.resolve("群系 河流").leafId());
		assertEquals("群系|minecraft:river", FindCommands.visibleTypeKey(targets.resolve("群系 河流")));
		assertEquals("结构|minecraft:village_desert", FindCommands.visibleTypeKey(targets.resolve("结构 村庄 沙漠村庄")));
		assertNull(FindCommands.visibleTypeKey(targets.resolve("结构 村庄")));
	}

	@Test
	void hideOnlySuggestsEnabledFinalLeaves() throws Exception {
		WorldgenData data = WorldgenData.load(worldgen("""
				{"structures":[
					{"id":"minecraft:village_desert","set":"minecraft:villages","x":0,"y":64,"z":0},
					{"id":"minecraft:village_plains","set":"minecraft:villages","x":64,"y":64,"z":0}
				],"catalog":{"categories":[
					{"scope":"结构","label":"村庄","leafIds":["minecraft:village_desert","minecraft:village_plains"]}
				],"leaves":[]}}
				"""), TestPackages.KEY);
		StructureNames structures = names("""
				{"minecraft:village_desert":"沙漠村庄","minecraft:village_plains":"平原村庄"}
				""");
		CommandTargets targets = CommandTargets.build(data, StructureCatalog.build(data, structures), structures, names("{}"));

		assertEquals(List.of("沙漠村庄"), targets.enabledLeafSuggestions(Set.of("结构|minecraft:village_desert")));
		assertEquals(List.of("沙漠村庄"), targets.enabledLeafSuggestions(Set.of("minecraft:village_desert")));
	}

	@Test
	void hideGuardToleratesLegacyBareIdsAndPrefersPrefixedScope() throws Exception {
		WorldgenData data = WorldgenData.load(worldgen("""
				{"structures":[
					{"id":"minecraft:village_desert","set":"minecraft:villages","x":0,"y":64,"z":0}
				],"catalog":{"categories":[
					{"scope":"结构","label":"村庄","leafIds":["minecraft:village_desert"]},
					{"scope":"群系","label":"河流","leafIds":["minecraft:river"]}
				],"leaves":[]}}
				"""), TestPackages.KEY);
		StructureNames structures = names("{\"minecraft:village_desert\":\"沙漠村庄\"}");
		StructureNames biomes = names("{\"minecraft:river\":\"河流\"}");
		CommandTargets targets = CommandTargets.build(data, StructureCatalog.build(data, structures), structures, biomes);
		CommandTargets.Selection selection = targets.resolve("结构 村庄 沙漠村庄");

		String legacyBareId = "minecraft:village_desert";
		String prefixedStructure = "结构|minecraft:village_desert";
		String wrongScopePrefix = "群系|minecraft:village_desert";

		assertTrue(FindCommands.typeVisible(Set.of(legacyBareId), selection),
				"旧版 settings.json 的裸 id 必须被视为已开启显示");
		assertTrue(FindCommands.typeVisible(Set.of(prefixedStructure), selection),
				"当前版本写入的前缀键必须被视为已开启显示");
		assertFalse(FindCommands.typeVisible(Set.of(wrongScopePrefix), selection),
				"群系前缀键不得让同名结构通过隐藏守卫");
		assertFalse(FindCommands.typeVisible(Set.of(), selection), "空集合不得通过隐藏守卫");
	}

	@Test
	void stripsQuickAnnotationSuffixAndExpandsNonTerminalCategory() throws Exception {
		WorldgenData data = WorldgenData.load(worldgen("""
				{"structures":[
					{"id":"minecraft:village_desert","set":"minecraft:villages","x":0,"y":64,"z":0},
					{"id":"nova_structures:village_jungle","set":"nova_structures:villages_jungle","x":0,"y":64,"z":0}
				],"catalog":{"categories":[
					{"scope":"结构","label":"村庄","leafIds":["minecraft:village_desert","nova_structures:village_jungle"]},
					{"scope":"群系","label":"河流","leafIds":["minecraft:river","minecraft:frozen_river"]}
				],"leaves":[]}}
				"""), TestPackages.KEY);
		StructureNames structures = names("{\"minecraft:village_desert\":\"沙漠村庄\",\"nova_structures:village_jungle\":\"丛林村庄\"}");
		StructureNames biomes = names("{\"minecraft:river\":\"河流\",\"minecraft:frozen_river\":\"冻河\"}");
		CommandTargets targets = CommandTargets.build(data, StructureCatalog.build(data, structures), structures, biomes);

		assertEquals("村庄", CommandTargets.stripQuickAnnotation("村庄·854m·预计6s"));
		assertEquals("结构 村庄", CommandTargets.stripQuickAnnotation("结构 村庄·854m·预计6s"));
		assertEquals("雪原村庄", CommandTargets.stripQuickAnnotation("雪原村庄·1200m·预计1m06s"));
		// 精确命中非终局分类(带标注后缀) → 直接展开叶子,三级菜单可达
		assertEquals(List.of("沙漠村庄", "丛林村庄"), targets.quickSuggestions("结构 村庄·854m·预计6s"));
		assertEquals(List.of("沙漠村庄", "丛林村庄"), targets.quickSuggestions("结构 村庄 "));
		// 同名叶子分类(河流=河流叶子)不展开,保持原行为
		assertEquals(List.of("河流"), targets.quickSuggestions("群系 河流"));
		// 执行解析:带标注的输入能剥干净并落到叶子
		assertEquals("nova_structures:village_jungle",
				targets.resolve("结构 丛林村庄·900m·预计7s").leafId());
	}

	private static Path worldgen(String body) throws Exception {
		String json = "{\"format\":\"xaero-find-worldgen\",\"schemaVersion\":2,\"coverage\":{\"failed\":[]}," + body.trim().substring(1);
		return TestPackages.xfg(json);
	}

	private static StructureNames names(String json) throws Exception {
		Path file = Files.createTempFile("oleda-command-targets", ".json");
		Files.writeString(file, json);
		return StructureNames.load(file);
	}
}
