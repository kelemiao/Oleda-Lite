package cn.oleda.find;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 临时诊断:倒出内嵌数据的结构分类分布(分类→叶子→实例数)。 */
class CatalogDumpTest {

	@Test
	void dumpCatalogDistribution() throws Exception {
		Path source = Path.of("src/main/resources/assets/oleda/worldgen.xfg");
		Assumptions.assumeTrue(Files.isRegularFile(source), "未提供真实离线数据包，跳过");
		try (InputStream in = OfflinePackageCodec.open(source, TestPackages.dataKeyOrSkip())) {
			WorldgenData d = WorldgenData.load(in);
			try (InputStream nin = OledaFind.class.getResourceAsStream("/assets/oleda/names.json")) {
				StructureNames sn = StructureNames.load(new InputStreamReader(nin, StandardCharsets.UTF_8));
				sn.mergeMissing(d.exportedLabels());
				StructureCatalog catalog = StructureCatalog.build(d, sn);
				System.out.println("=== 结构分类分布 (总实例 " + d.totalStructures() + ", 原始set " + d.allSets().size() + ") ===");
				for (StructureCatalog.Category c : catalog.categoriesMatching("")) {
					int total = 0;
					StringBuilder perLeaf = new StringBuilder();
					for (String leaf : c.childIds()) {
						int n = d.structuresOfId(leaf).size();
						total += n;
						perLeaf.append(sn.display(leaf)).append("=").append(n).append(" ");
					}
					System.out.println("[结构] " + c.displayName() + " 实例=" + total
							+ " 叶子" + c.childIds().size() + "个: " + perLeaf);
				}
				try (InputStream bin = OledaFind.class.getResourceAsStream("/assets/oleda/biomes.json")) {
					StructureNames bn = StructureNames.load(new InputStreamReader(bin, StandardCharsets.UTF_8));
					bn.mergeMissing(d.exportedLabels());
					System.out.println("=== RAW SETS ===");
				for (String s : d.allSets()) System.out.println("SET " + s);
				System.out.println("=== 群系分类 ===");
					for (WorldgenData.CatalogCategory c : d.exportedBiomeCategories()) {
						System.out.println("[群系] " + c.label() + " 叶子" + c.leafIds().size() + "个");
					}
				}
			}
		}
	}
}
