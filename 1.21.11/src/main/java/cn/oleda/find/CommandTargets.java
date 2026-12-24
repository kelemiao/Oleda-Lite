package cn.oleda.find;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 中文命令树的可搜索目录：范围 -> 分类 -> 最终叶子。 */
final class CommandTargets {
	enum Scope {
		STRUCTURE("结构"), BIOME("群系");
		final String label;
		Scope(String label) { this.label = label; }
	}

	record Category(Scope scope, String label, List<String> leafIds) {
		boolean terminal() { return leafIds.size() == 1; }
	}

	record Selection(Scope scope, Category category, String leafId) {
	}

	private final List<Category> categories;
	private final StructureNames structures;
	private final StructureNames biomes;

	private CommandTargets(List<Category> categories, StructureNames structures, StructureNames biomes) {
		this.categories = categories;
		this.structures = structures;
		this.biomes = biomes;
	}

	static CommandTargets build(WorldgenData data, StructureCatalog structures, StructureNames structureNames, StructureNames biomeNames) {
		List<Category> categories = new ArrayList<>();
		for (StructureCatalog.Category category : structures.categoriesMatching("")) {
			categories.add(new Category(Scope.STRUCTURE, category.displayName(), category.childIds()));
		}
		for (WorldgenData.CatalogCategory category : data.exportedBiomeCategories()) {
			categories.add(new Category(Scope.BIOME, category.label(), category.leafIds()));
		}
		return new CommandTargets(List.copyOf(categories), structureNames, biomeNames);
	}

	/** 仅用于“隐藏”：只返回当前已经常显的最终叶子，绝不提供范围或分类。 */
	List<String> enabledLeafSuggestions(Set<String> enabledTypes) {
		return enabledLeafSuggestions(enabledTypes, null);
	}

	List<String> enabledLeafSuggestions(Set<String> enabledTypes, String extraTypeKey) {
		LinkedHashSet<String> labels = new LinkedHashSet<>();
		for (Category category : categories) {
			for (String id : category.leafIds()) {
				if (enabledTypes.contains(category.scope().label + "|" + id) || enabledTypes.contains(id)) {
					labels.add(label(category.scope(), id));
				}
			}
		}
		if (extraTypeKey != null && extraTypeKey.indexOf('|') > 0) {
			Scope scope = extraTypeKey.startsWith("结构") ? Scope.STRUCTURE : Scope.BIOME;
			labels.add(label(scope, extraTypeKey.substring(extraTypeKey.indexOf('|') + 1)));
		}
		return List.copyOf(labels);
	}

	List<String> suggestions(String raw) {
		String input = normalize(stripQuickAnnotation(raw)).stripLeading();
		if (input.isBlank()) return List.of(Scope.STRUCTURE.label, Scope.BIOME.label);
		Scope explicit = scopePrefix(input);
		if (explicit != null) {
			if (input.equals(explicit.label)) return List.of(explicit.label);
			String rest = input.substring(explicit.label.length());
			if (rest.startsWith(" ")) rest = rest.substring(1);
			return scopedSuggestions(explicit, rest);
		}
		LinkedHashSet<String> out = new LinkedHashSet<>();
		for (Scope scope : Scope.values()) out.addAll(scopedSuggestions(scope, input));
		return List.copyOf(out);
	}

	/** 光标当前词在 greedyString 参数内的起点，供 Brigadier 只替换当前词。 */
	int replacementStart(String raw) {
		String input = normalize(raw);
		int lastSpace = -1;
		for (int index = 0; index < input.length(); index++) {
			if (Character.isWhitespace(input.charAt(index))) lastSpace = index;
		}
		return lastSpace + 1;
	}

	Selection resolve(String raw) {
		String input = clean(stripQuickAnnotation(raw));
		Scope explicit = scopePrefix(input);
		if (explicit != null) return resolveScoped(explicit, input.substring(explicit.label.length()).trim());
		List<Selection> matches = new ArrayList<>();
		for (Scope scope : Scope.values()) {
			Selection selection = resolveScoped(scope, input);
			if (selection != null) matches.add(selection);
		}
		return matches.size() == 1 ? matches.getFirst() : null;
	}

	/** 剥掉快速到达补全附带的距离/预计标注后缀(村庄·854m·预计6s → 村庄)。 */
	static String stripQuickAnnotation(String raw) {
		if (raw == null || raw.indexOf('·') < 0) return raw;
		return raw.replaceAll("·\\d+m·预计\\S+", "").replaceAll("  +", " ");
	}

	/** 快速到达专用:剥标注后正常导航;建议只剩"分类本身"且分类非终局时,直接展开下一级叶子(三级菜单)。 */
	List<String> quickSuggestions(String raw) {
		List<String> base = suggestions(raw);
		if (base.size() == 1) {
			for (Category category : categories) {
				if (!category.label().equals(base.get(0)) || hasSameNameLeaf(category)) continue;
				if (!category.terminal()) return leafLabels(category, "");
			}
		}
		return base;
	}

	/** 全部结构候选标签(分类+叶子),供后台标注预计算遍历;群系不标注,不在内。 */
	List<String> allStructureLabels() {
		LinkedHashSet<String> out = new LinkedHashSet<>();
		for (Category category : categories) {
			if (category.scope() != Scope.STRUCTURE) continue;
			out.add(category.label());
			for (String id : category.leafIds()) out.add(label(category.scope(), id));
		}
		return List.copyOf(out);
	}

	private List<String> scopedSuggestions(Scope scope, String rest) {
		if (rest.isBlank()) return topLevel(scope);
		if (Character.isWhitespace(rest.charAt(rest.length() - 1))) {
			String selected = rest.trim();
			if (exactLeafSelection(scope, selected) != null) return List.of();
			Category category = resolveCategory(scope, selected);
			return category == null ? List.of() : leafLabels(category, "");
		}
		String[] parts = rest.trim().split("\\s+", 2);
		String first = parts[0];
		Category exact = resolveCategory(scope, first);
		LinkedHashSet<String> out = new LinkedHashSet<>();
		if (exact != null && parts.length == 2) {
			List<String> exactLeaves = exactLeafLabels(exact, parts[1]);
			if (!exactLeaves.isEmpty()) return exactLeaves;
			out.addAll(leafLabels(exact, parts[1]));
			return List.copyOf(out);
		}

		List<String> exactLeaves = exactLeafLabels(scope, rest.trim());
		if (!exactLeaves.isEmpty()) return exactLeaves;
		for (Category category : categories(scope, "")) {
			if (category.label().equals(rest.trim())) return List.of(category.label());
		}
		for (Category category : categories(scope, first)) {
			boolean sameNameLeaf = hasSameNameLeaf(category);
			if (!sameNameLeaf) out.add(category.label());
			for (String id : category.leafIds()) out.add(label(scope, id));
		}
		for (Category category : categories(scope, "")) {
			for (String id : matchingLeaves(category, rest)) {
				out.add(label(scope, id));
			}
		}
		return List.copyOf(out);
	}

	private List<String> topLevel(Scope scope) {
		LinkedHashSet<String> out = new LinkedHashSet<>();
		for (Category category : categories(scope, "")) {
			if (category.terminal() || hasSameNameLeaf(category)) out.addAll(leafLabels(category, ""));
			else out.add(category.label());
		}
		return List.copyOf(out);
	}

	private boolean hasSameNameLeaf(Category category) {
		return category.leafIds().stream().anyMatch(id -> category.label().equals(label(category.scope(), id)));
	}

	private List<String> leafLabels(Category category, String query) {
		return matchingLeaves(category, query).stream().map(id -> label(category.scope(), id)).distinct().toList();
	}

	private List<String> exactLeafLabels(Category category, String query) {
		return category.leafIds().stream().map(id -> label(category.scope(), id))
				.filter(query.trim()::equals).distinct().toList();
	}

	private List<String> exactLeafLabels(Scope scope, String query) {
		return categories(scope, "").stream().flatMap(category -> exactLeafLabels(category, query).stream()).distinct().toList();
	}

	private Selection resolveScoped(Scope scope, String rest) {
		if (rest.isEmpty()) return null;
		String[] parts = rest.split("\\s+", 2);
		if (parts.length == 1) {
			Selection exactLeaf = exactLeafSelection(scope, rest);
			if (exactLeaf != null) return exactLeaf;
		}
		Category category = resolveCategory(scope, parts[0]);
		if (category != null) {
			if (parts.length == 1) return category.terminal() ? new Selection(scope, category, category.leafIds().getFirst()) : new Selection(scope, category, null);
			List<String> leaves = matchingLeaves(category, parts[1]);
			return leaves.size() == 1 ? new Selection(scope, category, leaves.getFirst()) : null;
		}
		Selection result = null;
		for (Category candidate : categories(scope, "")) {
			for (String id : matchingLeaves(candidate, rest)) {
				Selection selection = new Selection(scope, candidate, id);
				if (result != null && !result.leafId().equals(id)) return null;
				result = selection;
			}
		}
		return result;
	}

	private Selection exactLeafSelection(Scope scope, String query) {
		Selection result = null;
		for (Category category : categories(scope, "")) {
			for (String id : category.leafIds()) {
				if (!query.equals(label(scope, id))) continue;
				if (result != null && !result.leafId().equals(id)) return null;
				result = new Selection(scope, category, id);
			}
		}
		return result;
	}

	private Category resolveCategory(Scope scope, String query) {
		List<Category> matches = categories(scope, query);
		return matches.size() == 1 ? matches.getFirst() : null;
	}

	private List<Category> categories(Scope scope, String query) {
		return categories.stream().filter(category -> category.scope() == scope)
				.filter(category -> query.isBlank() || PinyinSearch.matches(query, category.label())).toList();
	}

	private List<String> matchingLeaves(Category category, String query) {
		return category.leafIds().stream().filter(id -> query.isBlank() || PinyinSearch.matches(query, label(category.scope(), id))).toList();
	}

	private String label(Scope scope, String id) {
		return (scope == Scope.STRUCTURE ? structures : biomes).display(id);
	}

	private static Scope scopePrefix(String input) {
		for (Scope scope : Scope.values()) {
			if (input.equals(scope.label) || input.startsWith(scope.label + " ")) return scope;
		}
		return null;
	}

	private static String clean(String raw) {
		return normalize(raw).trim();
	}

	private static String normalize(String raw) {
		return raw == null ? "" : raw.replace('：', ':').replace('，', ',');
	}
}
