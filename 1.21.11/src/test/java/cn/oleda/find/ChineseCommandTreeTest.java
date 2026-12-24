package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.mojang.brigadier.suggestion.Suggestions;

import org.junit.jupiter.api.Test;

class ChineseCommandTreeTest {

    @Test
    void animationCommandsNeverAppearInPrefixSuggestions() throws Exception {
        var complete = FindCommands.class.getDeclaredMethod("complete", String.class,
                CommandTargets.class, FindConfig.class);
        complete.setAccessible(true);
        for (String prefix : List.of("g", "gt", "gta", "yl", "ylgta", "默认", "yl默认")) {
            Object completion = complete.invoke(null, prefix, null, null);
            var labels = completion.getClass().getDeclaredMethod("labels");
            labels.setAccessible(true);
            org.junit.jupiter.api.Assertions.assertEquals(List.of(), labels.invoke(completion), prefix);
        }
    }

	@Test
	void exposesTheChineseRootCommandsInSpecifiedOrder() {
		assertEquals(List.of("标记", "快速到达", "查找", "隐藏标记", "设置"), FindCommands.rootLabels());
	}

	@Test
	void orderedSuggestionsPreserveSemanticOrderAndReplaceOnlyTheCurrentToken() {
		Suggestions suggestions = FindCommands.orderedSuggestions(
				"/xfind 标记 cz", 10, List.of("村庄", "沙漠村庄", "丛林村庄"));

		assertEquals(List.of("村庄", "沙漠村庄", "丛林村庄"),
				suggestions.getList().stream().map(item -> item.getText()).toList());
		assertEquals("/xfind 标记 村庄", suggestions.getList().getFirst().apply("/xfind 标记 cz"));
	}

	@Test
	void matchesChinesePinyinMixedInputForVillageVariants() {
		assertEquals(true, PinyinSearch.matches("村zhuang", "沙漠村庄"));
	}

	@Test
	void rootMenuDropsShowAndListAndRenamesHideToHideMarkers() throws Exception {
		assertEquals(List.of("隐藏标记"), completionLabels("隐藏"));
		assertEquals(List.of(), completionLabels("隐藏 "));
		assertEquals(List.of(), completionLabels("显示"));
		assertEquals(List.of(), completionLabels("list"));
	}

	@Test
	void settingsMenuListsEveryOptionAndItsValues() throws Exception {
		assertEquals(List.of("选择飞行模式", "设置界面", "启用激流烟花", "到达后自动同意", "手握烟花/三叉戟时显示"),
				completionLabels("设置 "));
		assertEquals(List.of("设置界面"), completionLabels("设置 设置"));
		assertEquals(List.of("自动", "三叉戟", "烟花"), completionLabels("设置 选择飞行模式 "));
		assertEquals(List.of("三叉戟"), completionLabels("设置 选择飞行模式 三"));
		assertEquals(List.of("开", "关"), completionLabels("设置 启用激流烟花 "));
		assertEquals(List.of("开", "关"), completionLabels("设置 到达后自动同意 "));
		assertEquals(List.of("开", "关"), completionLabels("设置 手握烟花/三叉戟时显示 "));
		assertEquals(List.of(), completionLabels("设置 不存在 "));
	}

	@Test
	void settingsMenuOptionsStillSupportPinyinHints() throws Exception {
		assertEquals(List.of("选择飞行模式"), completionLabels("设置 选择"));
		assertEquals(List.of("启用激流烟花"), completionLabels("设置 启"));
	}

	private static List<String> completionLabels(String raw) throws Exception {
		var complete = FindCommands.class.getDeclaredMethod("complete", String.class,
				CommandTargets.class, FindConfig.class);
		complete.setAccessible(true);
		Object completion = complete.invoke(null, raw, null, null);
		var labels = completion.getClass().getDeclaredMethod("labels");
		labels.setAccessible(true);
		return ((List<?>) labels.invoke(completion)).stream().map(String::valueOf).toList();
	}

	@Test
	void f4TogglePromptUsesWhiteTextAndColoredState() throws Exception {
		String source = Files.readString(Path.of("src/main/java/cn/oleda/find/FindCommands.java"));
		org.junit.jupiter.api.Assertions.assertTrue(
				source.contains("OverlayNotice.actionBar(\"\u00a7f已切换 F4 实时扫描 为 \""),
				"F4 toggle prompt has a white prefix");
		org.junit.jupiter.api.Assertions.assertTrue(
				source.contains("+ (scanToggle ? \"\u00a7a开启\" : \"\u00a7c关闭\"));"),
				"F4 toggle prompt colours only the state");
	}
}
