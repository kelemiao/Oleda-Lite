package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class MarkerServiceSanitizeTest {

	private static boolean validIdentifierPath(String path) {
		if (path.isEmpty()) {
			return false;
		}
		for (char c : path.toCharArray()) {
			boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
					|| c == '/' || c == '.' || c == '_' || c == '-';
			if (!ok) {
				return false;
			}
		}
		return true;
	}

	@Test
	void prefixedTypeKeysProduceValidIdentifierPaths() {
		assertTrue(validIdentifierPath(MarkerService.sanitize("结构|nova_structures:village_jungle")));
		assertTrue(validIdentifierPath(MarkerService.sanitize("群系|minecraft:river")));
	}

	@Test
	void legacyBareIdsKeepLegacyOutput() {
		assertEquals("minecraft_jungle_temples", MarkerService.sanitize("minecraft:jungle_temples"));
		assertEquals("nova_structures_villages_jungle", MarkerService.sanitize("nova_structures:villages_jungle"));
	}

	@Test
	void realisticKeysStayDistinct() {
		Set<String> seen = new LinkedHashSet<>();
		for (String key : new String[] {
				"结构|minecraft:village_desert",
				"群系|minecraft:village_desert",
				"minecraft:village_desert",
				"结构|nova_structures:village_jungle",
				"群系|minecraft:river"}) {
			seen.add(MarkerService.sanitize(key));
		}
		assertEquals(5, seen.size());
	}
}