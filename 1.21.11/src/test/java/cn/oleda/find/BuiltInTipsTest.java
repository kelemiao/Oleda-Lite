package cn.oleda.find;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BuiltInTipsTest {
    @TempDir Path dir;
    private FindConfig read(String json) throws Exception {
        Path file = dir.resolve("config/oleda/settings-lite.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, json);
        FindConfig config = new FindConfig(dir);
        config.load();
        return config;
    }
    @Test void newInstallIncludesAllTenTips() {
        assertEquals(10, new FindConfig(dir).tips.size());
        assertTrue(FindConfig.builtInTips().contains("感谢hay的赞助。"));
        assertTrue(FindConfig.builtInTips().contains("连续按3次跳跃键+背包键可退出任务"));
    }
    @Test void untouchedLegacyDefaultsUpgrade() throws Exception {
        assertEquals(FindConfig.builtInTips(), read("{\"tips\":[\"Tips:可乐猫是猫\"]}").tips);
        assertEquals(10, read("{\"tips\":[\"Tips:可乐猫是猫\"]}").tips.size());
    }
    @Test void missingAndEmptyTipsRestoreDefaults() throws Exception {
        assertEquals(FindConfig.builtInTips(), read("{}").tips);
        assertEquals(FindConfig.builtInTips(), read("{\"tips\":[]}").tips);
    }
    @Test void customTipsRemainExactlyAsConfigured() throws Exception {
        assertEquals(List.of("自己的提示", "Tips:可乐猫是猫"),
            read("{\"tips\":[\"自己的提示\",\"Tips:可乐猫是猫\"]}").tips);
    }
}
