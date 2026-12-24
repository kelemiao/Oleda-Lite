package cn.oleda.find;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 面向命令的中文结构目录：保留原始集合，同时合并同一中文主类下的变种。 */
public final class StructureCatalog {

	public record Category(String displayName, List<String> childIds, List<String> rawSets) {
	}

	private final Map<String, Category> byDisplay;
	private final Map<String, Category> byRawSet;

	private StructureCatalog(Map<String, Category> byDisplay, Map<String, Category> byRawSet) {
		this.byDisplay = byDisplay;
		this.byRawSet = byRawSet;
	}

	public static StructureCatalog build(WorldgenData data, StructureNames names) {
		if (!data.exportedStructureCategories().isEmpty()) {
			return buildFromExportedCategories(data);
		}
		Map<String, LinkedHashSet<String>> idsByDisplay = new LinkedHashMap<>();
		Map<String, List<String>> setsByDisplay = new LinkedHashMap<>();
		for (String set : data.allSets()) {
			String display = names.display(set);
			idsByDisplay.computeIfAbsent(display, unused -> new LinkedHashSet<>()).addAll(data.childIdsOfSet(set));
			setsByDisplay.computeIfAbsent(display, unused -> new ArrayList<>()).add(set);
		}

		// 当一个一级中文类别也是其他具体结构名的尾部时，收纳跨 set 的全部变种。
		for (Map.Entry<String, LinkedHashSet<String>> entry : idsByDisplay.entrySet()) {
			String categoryName = entry.getKey();
			for (WorldgenData.StructRec rec : data.allStructures()) {
				String childName = names.display(rec.id());
				if (!childName.equals(categoryName) && childName.endsWith(categoryName)) {
					entry.getValue().add(rec.id());
				}
			}
		}

		Map<String, Category> byDisplay = new LinkedHashMap<>();
		Map<String, Category> byRawSet = new LinkedHashMap<>();
		for (Map.Entry<String, LinkedHashSet<String>> entry : idsByDisplay.entrySet()) {
			String display = entry.getKey();
			Category category = new Category(display, List.copyOf(entry.getValue()), List.copyOf(setsByDisplay.get(display)));
			byDisplay.put(display, category);
			for (String set : category.rawSets()) {
				byRawSet.put(set, category);
			}
		}
		return new StructureCatalog(byDisplay, byRawSet);
	}

	private static StructureCatalog buildFromExportedCategories(WorldgenData data) {
		Map<String, Category> byDisplay = new LinkedHashMap<>();
		for (WorldgenData.CatalogCategory exported : data.exportedStructureCategories()) {
			LinkedHashSet<String> ids = new LinkedHashSet<>();
			for (String id : exported.leafIds()) {
				if (!data.structuresOfId(id).isEmpty()) ids.add(id);
			}
			if (!ids.isEmpty()) {
				byDisplay.put(exported.label(), new Category(exported.label(), List.copyOf(ids), List.of()));
			}
		}
		return new StructureCatalog(byDisplay, Map.of());
	}

	public List<Category> categoriesMatching(String input) {
		String query = normalize(input);
		return byDisplay.values().stream()
				.filter(category -> query.isEmpty() || PinyinSearch.matches(query, category.displayName()))
				.sorted((a, b) -> a.displayName().compareTo(b.displayName()))
				.toList();
	}

	public Category resolveCategory(String raw) {
		String input = raw == null ? "" : raw.trim();
		Category direct = byDisplay.get(input);
		if (direct != null) {
			return direct;
		}
		direct = byRawSet.get(input);
		if (direct != null) {
			return direct;
		}
		List<Category> matches = categoriesMatching(input);
		return matches.size() == 1 ? matches.getFirst() : null;
	}

	public List<String> childIdsMatching(Category category, String input, StructureNames names) {
		String query = normalize(input);
		return category.childIds().stream()
				.filter(id -> query.isEmpty() || PinyinSearch.matches(query, names.display(id)))
				.toList();
	}

	public String resolveChildId(Category category, String raw, StructureNames names) {
		String input = raw == null ? "" : raw.trim();
		for (String id : category.childIds()) {
			if (id.equals(input) || names.display(id).equals(input)) {
				return id;
			}
		}
		List<String> matches = childIdsMatching(category, input, names);
		return matches.size() == 1 ? matches.getFirst() : null;
	}

	/**
	 * 解析一个可常显的最终结构叶子。类别本身故意返回 null，防止一次启用整类数千个标点。
	 */
	public String resolveFinalLeaf(String raw, StructureNames names) {
		String input = raw == null ? "" : raw.trim();
		if (input.startsWith("结构")) input = input.substring(2).trim();
		if (input.isEmpty()) return null;
		String exactLeaf = uniqueExactLeaf(input, names);
		if (exactLeaf != null) return exactLeaf;
		String[] parts = input.split("\\s+", 2);
		Category category = resolveCategory(parts[0]);
		if (category != null) {
			return parts.length == 2 ? resolveChildId(category, parts[1], names) : null;
		}
		String result = null;
		for (Category candidate : categoriesMatching("")) {
			List<String> matches = childIdsMatching(candidate, input, names);
			if (matches.size() != 1) continue;
			if (result != null && !result.equals(matches.getFirst())) return null;
			result = matches.getFirst();
		}
		return result;
	}

	private String uniqueExactLeaf(String input, StructureNames names) {
		String result = null;
		for (Category category : categoriesMatching("")) {
			for (String id : category.childIds()) {
				if (!id.equals(input) && !names.display(id).equals(input)) continue;
				if (result != null && !result.equals(id)) return null;
				result = id;
			}
		}
		return result;
	}

	public List<WorldgenData.StructRec> structuresOf(Category category, WorldgenData data) {
		List<WorldgenData.StructRec> out = new ArrayList<>();
		for (String id : category.childIds()) {
			out.addAll(data.structuresOfId(id));
		}
		return out;
	}

	private static String normalize(String input) {
		return input == null ? "" : input.toLowerCase(Locale.ROOT).trim();
	}
}
