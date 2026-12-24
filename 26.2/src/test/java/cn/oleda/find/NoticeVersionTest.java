package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class NoticeVersionTest {
    @Test
    void usesTheRuntimeMinecraftFlavorInsteadOfAHardCodedVersion() {
        assertEquals("Oleda 26.2 1.13.83", Notice.displayVersion("26.2", "1.13.83"));
    }
}
