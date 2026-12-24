package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import baritone.api.utils.Helper;

/** 内嵌 Baritone 默认不得向前台发消息(聊天/toast/桌面通知),只走控制台。 */
class BaritoneForegroundMuteTest {

	@Test
	void foregroundMutedByDefault() {
		assertTrue(Helper.ForegroundGate.muted,
				"内嵌 Baritone 默认必须静音前台消息;排障时用 Helper.setForegroundMuted(false) 临时打开");
	}
}
