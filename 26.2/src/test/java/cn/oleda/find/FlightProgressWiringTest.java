package cn.oleda.find;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 飞行进度条:目标值是真实进度,不套缓动曲线;非线性只留在条的跟随里(2026-12-13 用户实测)。 */
class FlightProgressWiringTest {

	@Test
	void flightBarFollowsTheRealProgressAndEasesOnlyInMotion() throws Exception {
		String hud = Files.readString(
				Path.of("src/main/java/cn/oleda/find/FastArrivalHud.java"),
				StandardCharsets.UTF_8
		);
		assertFalse(hud.contains("easeInOut("), "进度数值上不能再套缓动曲线:匀速飞行时条会先慢后快");
		assertTrue(hud.contains("return CineMath.clamp01((float) raw);"), "条的目标值就是逐帧算出的真实进度");
		assertTrue(hud.contains("double target = frameLiveProgress(mc);"), "条以真实进度为目标");
		assertTrue(hud.contains("return SILKY_BAR.update(target, dt);"), "平滑只发生在跟随里");
		assertTrue(hud.contains("SILKY_BAR.reset();"), "新航班开始时重置跟随");
	}
}
