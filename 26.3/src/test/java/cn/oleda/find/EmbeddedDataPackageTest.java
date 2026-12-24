package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;

import org.junit.jupiter.api.Test;

/** Shipped resources omit the full index and pictures; release source data still parses. */
class EmbeddedDataPackageTest {

    @Test
    void largePayloadsAreAbsentFromProcessedMainResources() {
        for (String name : new String[]{"worldgen.xfg","waypoints.bin","waypoints.meta.json"}) {
            org.junit.jupiter.api.Assertions.assertFalse(java.nio.file.Files.exists(
                    java.nio.file.Path.of("build/resources/main/assets/oleda",name)),name);
        }
    }

    @Test
    void externalWorldgenPackageDecryptsAndParses() throws Exception {
        var path=java.nio.file.Path.of("src/main/resources/assets/oleda/worldgen.xfg");
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.isRegularFile(path), "未提供真实离线数据包，跳过");
        try (InputStream in = OfflinePackageCodec.open(path, TestPackages.dataKeyOrSkip())) {
            WorldgenData d = WorldgenData.load(in);
            assertTrue(d.totalStructures() > 1000, "真实结构数据量异常");
            assertTrue(d.allSets().size() > 10, "真实结构类型数异常");
        }
    }

	@Test
	void embeddedNameMapsParse() throws Exception {
		try (InputStream in = OledaFind.class.getResourceAsStream("/assets/oleda/names.json")) {
			assertTrue(in != null, "内嵌 names.json 缺失");
			StructureNames sn = StructureNames.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
			assertTrue(sn.has("minecraft:trial_chambers"), "内嵌 names.json 缺少试验密室中文名");
		}
		try (InputStream in = OledaFind.class.getResourceAsStream("/assets/oleda/biomes.json")) {
			assertTrue(in != null, "内嵌 biomes.json 缺失");
			StructureNames biomes = StructureNames.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
			assertTrue(biomes.has("minecraft:plains"), "内嵌 biomes.json 缺少平原中文名");
		}
	}
}
