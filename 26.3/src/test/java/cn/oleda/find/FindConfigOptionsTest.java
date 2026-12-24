package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

class FindConfigOptionsTest {

	@Test
	void usesCompatibleDefaultsForTrackingLineOptions() throws Exception {
		FindConfig config = new FindConfig(Files.createTempDirectory("oleda-options"));

		assertFalse(config.followProjectileTracking);
		assertEquals(5.0f, config.lineWidth);
		assertEquals(1.0f, config.lineSmoothing);
		assertEquals(5000L, config.temporaryLineDurationMs);
		assertEquals(8, config.maxTemporaryLines);
		assertTrue(config.fastArrivalEnabled);
		assertEquals("https://edge.olela.online/api", config.fastArrivalApiUrl);
		assertEquals("olela-fast-arrival-local-v1", config.fastArrivalToken);
	}

	@Test
	void migratesLegacyLoopbackDefaultToPublicApi() throws Exception {
		// 20260906 服务端加固后 3011 不再对玩家开放:老配置里存的旧默认值必须自动迁到公网 /api。
		var directory = Files.createTempDirectory("oleda-fast-arrival-legacy");
		FindConfig config = new FindConfig(directory);
		config.fastArrivalApiUrl = "http://127.0.0.1:3011";
		config.save();

		FindConfig loaded = new FindConfig(directory);
		loaded.load();
		assertEquals("https://edge.olela.online/api", loaded.fastArrivalApiUrl);
	}

	@Test
	void migratesCloudflareDefaultToDirectNode() throws Exception {
		// 20260925 入口从 Cloudflare 橙云迁到香港节点直连(实测延迟 5.3 倍、吞吐约 10 倍)。
		// 玩家配置里存的旧默认地址必须自动迁移,否则更新 mod 后仍走老路。
		var directory = Files.createTempDirectory("oleda-fast-arrival-cf");
		FindConfig config = new FindConfig(directory);
		config.fastArrivalApiUrl = "https://www.olela.online/api";
		config.save();

		FindConfig loaded = new FindConfig(directory);
		loaded.load();
		assertEquals("https://edge.olela.online/api", loaded.fastArrivalApiUrl);
	}

	@Test
	void persistsAndNormalizesFastArrivalSettings() throws Exception {
		var directory = Files.createTempDirectory("oleda-fast-arrival");
		FindConfig config = new FindConfig(directory);
		config.fastArrivalEnabled = false;
		config.fastArrivalApiUrl = "  http://localhost:3011/// ";
		config.fastArrivalToken = "  test-token  ";
		config.save();

		FindConfig loaded = new FindConfig(directory);
		loaded.load();
		// Lite：bot 飞行不开放，不论文件里存的是什么。
		assertFalse(loaded.fastArrivalEnabled);
		assertEquals("http://localhost:3011", loaded.fastArrivalApiUrl);
		assertEquals("test-token", loaded.fastArrivalToken);
	}

	@Test
	void writesProjectileTrackingDisabledForNewInstallations() throws Exception {
		FindConfig config = new FindConfig(Files.createTempDirectory("oleda-new-install"));
		config.save();

		try (var reader = Files.newBufferedReader(config.settingsFile())) {
			assertFalse(JsonParser.parseReader(reader).getAsJsonObject()
					.get("followProjectileTracking").getAsBoolean());
		}
	}

	@Test
	void persistsTrackingLineOptionsAlongsideExistingSettings() throws Exception {
		var directory = Files.createTempDirectory("oleda-options");
		FindConfig config = new FindConfig(directory);
		config.followProjectileTracking = true;
		config.lineWidth = 4.5f;
		config.lineSmoothing = 0.8f;
		config.temporaryLineDurationMs = 7200L;
		config.maxTemporaryLines = 12;
		config.save();

		FindConfig loaded = new FindConfig(directory);
		loaded.load();

		assertEquals(true, loaded.followProjectileTracking);
		assertEquals(4.5f, loaded.lineWidth);
		assertEquals(0.8f, loaded.lineSmoothing);
		assertEquals(7200L, loaded.temporaryLineDurationMs);
		assertEquals(12, loaded.maxTemporaryLines);
	}

	@Test
	void persistsWhitespaceDepthEnhanced() throws Exception {
		var directory = Files.createTempDirectory("oleda-ws-depth");
		FindConfig config = new FindConfig(directory);
		assertTrue(config.whitespaceDepthEnhanced);
		config.whitespaceDepthEnhanced = false;
		config.save();

		FindConfig loaded = new FindConfig(directory);
		loaded.load();
		assertFalse(loaded.whitespaceDepthEnhanced);
	}

	@Test
	void preservesTheFinderLiteSpecificSixteenPixelLineWidth() throws Exception {
		FindConfig config = new FindConfig(Files.createTempDirectory("oleda-options"));
		config.lineWidth = 16.0f;
		config.normalizeLineOptions();

		assertEquals(16.0f, config.lineWidth);
	}

	@Test
	void persistsSelectedTargetAcrossClientSessions() throws Exception {
		var directory = Files.createTempDirectory("oleda-target");
		FindConfig config = new FindConfig(directory);
		config.setTarget(120, 70, -45, "村庄", "target-0", "结构|minecraft:village", "minecraft:overworld");
		config.save();

		FindConfig loaded = new FindConfig(directory);
		loaded.load();

		assertTrue(loaded.hasTarget());
		assertEquals(120, loaded.targetX);
		assertEquals(70, loaded.targetY);
		assertEquals(-45, loaded.targetZ);
		assertEquals("村庄", loaded.targetName);
		assertEquals("target-0", loaded.targetWaypointId);
		assertEquals("结构|minecraft:village", loaded.targetTypeKey);
		assertEquals("minecraft:overworld", loaded.targetDimension);
	}

	@Test
	void clearingSelectedTargetRemovesPersistedTarget() throws Exception {
		var directory = Files.createTempDirectory("oleda-target");
		FindConfig config = new FindConfig(directory);
		config.setTarget(1, 2, 3, "目标", "id", null, null);
		config.clearTarget();
		config.save();

		FindConfig loaded = new FindConfig(directory);
		loaded.load();

		assertFalse(loaded.hasTarget());
	}

	@Test
	void shipsDefaultTipsIncludingTheCokeCat() throws Exception {
		FindConfig config = new FindConfig(Files.createTempDirectory("oleda-tips"));

		assertTrue(config.tips.stream().anyMatch(tip -> tip.contains("可乐猫是猫")));
	}

	@Test
	void persistsCustomizedTipsAcrossSessions() throws Exception {
		var directory = Files.createTempDirectory("oleda-tips");
		FindConfig config = new FindConfig(directory);
		config.tips.clear();
		config.tips.add("自定义贴士一");
		config.tips.add("自定义贴士二");
		config.save();

		FindConfig loaded = new FindConfig(directory);
		loaded.load();

		assertEquals(2, loaded.tips.size());
		assertEquals("自定义贴士一", loaded.tips.get(0));
		assertEquals("自定义贴士二", loaded.tips.get(1));
	}
}
