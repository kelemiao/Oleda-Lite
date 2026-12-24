package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ScanLimitTest {

	@Test
	void defaultsToFourWhenUnspecified() {
		assertEquals(4, FindCommands.scanLimit(""));
		assertEquals(4, FindCommands.scanLimit("   "));
	}

	@Test
	void parsesExplicitCount() {
		assertEquals(1, FindCommands.scanLimit("1"));
		assertEquals(6, FindCommands.scanLimit("6"));
		assertEquals(20, FindCommands.scanLimit("20"));
	}

	@Test
	void clampsUpperBoundToTwenty() {
		assertEquals(20, FindCommands.scanLimit("21"));
		assertEquals(20, FindCommands.scanLimit("999"));
	}

	@Test
	void rejectsInvalidInput() {
		assertEquals(-1, FindCommands.scanLimit("0"));
		assertEquals(-1, FindCommands.scanLimit("-3"));
		assertEquals(-1, FindCommands.scanLimit("abc"));
		assertEquals(-1, FindCommands.scanLimit("4个"));
	}
}