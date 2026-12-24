package cn.oleda.find;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 结构中文名映射：读取 config/oleda/names.json（由导出管线生成，
 * 原版表 + DNT structure.dnt.* 词条），缺失时回退到英文短名。
 */
public final class StructureNames {

	private final Map<String, String> names = new HashMap<>();

	public static StructureNames load(Path file) {
		if (!Files.exists(file)) {
			System.out.println("[Oleda] 未找到 names.json（中文名映射），用英文短名显示: " + file);
			return new StructureNames();
		}
		try {
			return load(Files.newBufferedReader(file, StandardCharsets.UTF_8));
		} catch (IOException e) {
			System.out.println("[Oleda] names.json 读取失败，用英文短名显示: " + e.getMessage());
			return new StructureNames();
		}
	}

	/** 从流读取中文名映射（外部 Reader 或 jar 内嵌资源共用）。 */
	public static StructureNames load(Reader raw) {
		StructureNames sn = new StructureNames();
		try (Reader r = raw) {
			JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
			for (var e : o.entrySet()) {
				sn.names.put(e.getKey(), e.getValue().getAsString());
			}
		} catch (IOException | RuntimeException e) {
			System.out.println("[Oleda] names.json 读取失败，用英文短名显示: " + e.getMessage());
		}
		return sn;
	}

	/** 显示名：中文名；缺省回退「冒号后的英文短名」。 */
	public String display(String id) {
		String n = names.get(id);
		if (n != null && !n.isBlank()) {
			return n;
		}
		int i = id.indexOf(':');
		return i >= 0 ? id.substring(i + 1) : id;
	}

	/** 标点符号：优先取中文名首字符（如「远」），否则 'S'。 */
	public String markerInitial(String id) {
		String n = names.get(id);
		if (n != null && !n.isBlank() && n.length() > 0) {
			String c = n.substring(0, 1);
			if (c.codePointAt(0) > 127) {
				return c;
			}
		}
		return "S";
	}

	public boolean has(String id) {
		return names.containsKey(id);
	}

	/** 导出索引携带的中文名优先用于补齐旧的本地映射文件。 */
	void mergeMissing(Map<String, String> additions) {
		for (var entry : additions.entrySet()) {
			if (entry.getValue() != null && !entry.getValue().isBlank()) {
				names.putIfAbsent(entry.getKey(), entry.getValue());
			}
		}
	}
}
