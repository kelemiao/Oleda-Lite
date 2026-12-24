package cn.oleda.find.secure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Field;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;

/** 防篡改自检:清单对账的判定、挑战哈希的读取路径。 */
class IntegrityCheckTest {

    @Test
    void verifyAgainstDetectsTamperAndMissing() throws Exception {
        Path dir = Files.createTempDirectory("integrity");
        Path jar = dir.resolve("t.jar");
        byte[] good = "not-really-a-class".getBytes();
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("cn/example/A.class"));
            zos.write(good);
            zos.closeEntry();
        }
        String ok = "{\"v\":1,\"classes\":{\"cn/example/A\":\"" + IntegrityCheck.sha256Hex(good) + "\"}}";
        assertTrue(IntegrityCheck.verifyAgainst(jar, ok));

        String wrongHash = "{\"v\":1,\"classes\":{\"cn/example/A\":\"" + "0".repeat(64) + "\"}}";
        assertFalse(IntegrityCheck.verifyAgainst(jar, wrongHash));

        String missingClass = "{\"v\":1,\"classes\":{\"cn/example/B\":\"" + "0".repeat(64) + "\"}}";
        assertFalse(IntegrityCheck.verifyAgainst(jar, missingClass));
        assertFalse(IntegrityCheck.verifyAgainst(jar, null),
                "发布 jar 缺失 integrity.json 必须 fail-closed");
        assertFalse(IntegrityCheck.verifyAgainst(jar, "{\"v\":1,\"classes\":{}}"),
                "空清单不能当作校验通过");
    }

    @Test
    void hashClassesReadsOwnCodeSource() {
        // 测试环境 code source 是 classes 目录(非 jar):同一套读取路径要能工作
        var hashes = IntegrityCheck.hashClasses(List.of("cn/oleda/find/secure/IntegrityCheck"));
        assertFalse(hashes.isEmpty(), "应从自身 classes 读到 IntegrityCheck 并算出哈希");
        assertEquals(64, hashes.values().iterator().next().length());
        // 不存在的类不进结果(服务器按缺失判失败)
        assertTrue(IntegrityCheck.hashClasses(List.of("cn/oleda/find/secure/NoSuchClass")).isEmpty());
    }

    @Test
    void devClassesDirectoryPassesOnlyAfterTheCheckCompletes() throws Exception {
        IntegrityCheck.warmUp();
        long deadline = System.currentTimeMillis() + 5_000L;
        while (IntegrityCheck.selfCheckPending() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
        assertFalse(IntegrityCheck.selfCheckPending(), "开发自检也必须真正完成");
        assertTrue(IntegrityCheck.selfCheckPassed());
    }

    @Test
    void unfinishedSelfCheckDoesNotPass() throws Exception {
        Field field = IntegrityCheck.class.getDeclaredField("selfPassed");
        field.setAccessible(true);
        Object previous = field.get(null);
        try {
            field.set(null, null);
            assertFalse(IntegrityCheck.selfCheckPassed(),
                    "异步自检尚未完成时不能提前放行");
        } finally {
            field.set(null, previous);
        }
    }
}
