package cn.oleda.find;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.sourceforge.pinyin4j.PinyinHelper;

/**
 * 中文显示名的无声调拼音匹配，支持全拼前缀和首字母缩写。
 *
 * <p><b>2026-10-23 性能修复</b>：这里的正则原来全部是 {@code String.replaceAll}/{@code matches}
 * 的写法 —— 每次调用都要现编译 3 个 {@code Pattern}。结构页的搜索每帧要对「每个类别的每个
 * 子结构名」各调一次 {@code matches}，于是每帧几百次正则编译，打字时直接卡死。
 * 现在正则全部提到静态常量，并且<b>显示名的拼音展开结果按名字缓存</b>
 * （结构名是常量表，同一批名字每帧被重复问几百次）。
 */
public final class PinyinSearch {
	private static final Pattern MIXED_TOKENS = Pattern.compile("[a-z0-9]+|[\\u4e00-\\u9fff]+");
	/** {@link #normalize} 用：只留小写字母 / 数字 / 汉字。 */
	private static final Pattern NON_WORD = Pattern.compile("[^a-z0-9\\u4e00-\\u9fff]");
	/** 去掉声调数字（pinyin4j 的读数形如 {@code zhuang1}）。 */
	private static final Pattern DIGITS = Pattern.compile("[0-9]");
	/** 纯 ASCII 查询串（不需要再走混合分词）。 */
	private static final Pattern ASCII_QUERY = Pattern.compile("[a-z0-9]+");

	private PinyinSearch() {
	}

	/** 一个显示名的展开结果：规范化原名 + 全拼 + 首字母。 */
	private record Expanded(String display, String full, String initials) {}

	/** 名字 → 展开结果。结构目录只有几百个名字，常驻一份完全划算。 */
	private static final java.util.concurrent.ConcurrentHashMap<String, Expanded> CACHE =
			new java.util.concurrent.ConcurrentHashMap<>();
	/** 上一条搜索词和它的规范化结果(不可变的一对,整体替换):输入框每敲一下,
	 *  整页每一行都会来问一次,而搜索词其实没变。 */
	private static volatile String[] lastQuery = {null, ""};

	public static boolean matches(String input, String displayName) {
		String query = normalizedQuery(input);
		if (query.isEmpty()) {
			return true;
		}
		Expanded e = expand(displayName);
		String display = e.display();
		if (display.contains(query)) {
			return true;
		}
		String full = e.full();
		String initials = e.initials;
		if (full.startsWith(query) || initials.startsWith(query)) {
			return true;
		}
		if (ASCII_QUERY.matcher(query).matches()) {
			return false;
		}
		Matcher tokens = MIXED_TOKENS.matcher(query);
		while (tokens.find()) {
			String token = tokens.group();
			int cp = token.codePointAt(0);
			if (cp >= 0x4e00 && cp <= 0x9fff) {
				if (!display.contains(token)) return false;
			} else if (!full.contains(token) && !initials.startsWith(token)) {
				return false;
			}
		}
		return true;
	}

	private static Expanded expand(String displayName) {
		String key = displayName == null ? "" : displayName;
		Expanded hit = CACHE.get(key);
		if (hit != null) return hit;
		Expanded built = build(key);
		if (CACHE.size() < 20_000) {   // 防御：异常数据下不让缓存无限长
			CACHE.put(key, built);
		}
		return built;
	}

	private static Expanded build(String displayName) {
		String display = normalize(displayName);
		StringBuilder full = new StringBuilder();
		StringBuilder initials = new StringBuilder();
		for (int i = 0; i < displayName.length(); i++) {
			char c = displayName.charAt(i);
			String[] readings = PinyinHelper.toHanyuPinyinStringArray(c);
			if (readings != null && readings.length > 0) {
				String reading = DIGITS.matcher(normalize(readings[0])).replaceAll("");
				if (reading.isEmpty()) continue;
				full.append(reading);
				initials.append(reading.charAt(0));
			} else if (Character.isLetterOrDigit(c)) {
				String ascii = String.valueOf(c).toLowerCase(Locale.ROOT);
				full.append(ascii);
				initials.append(ascii.charAt(0));
			}
		}
		return new Expanded(display, full.toString(), initials.toString());
	}

	private static String normalizedQuery(String input) {
		String[] last = lastQuery;
		if (java.util.Objects.equals(input, last[0])) return last[1];
		String query = normalize(input);
		lastQuery = new String[] {input, query};
		return query;
	}

	private static String normalize(String value) {
		return value == null ? "" : NON_WORD.matcher(value.toLowerCase(Locale.ROOT)).replaceAll("");
	}
}
