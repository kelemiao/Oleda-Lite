package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class NoticeVersionTest {
    @Test
    void usesTheRuntimeMinecraftFlavorInsteadOfAHardCodedVersion() {
        assertEquals("Oleda 1.21.11 1.13.83", Notice.displayVersion("1.21.11", "1.13.83"));
    }
}
