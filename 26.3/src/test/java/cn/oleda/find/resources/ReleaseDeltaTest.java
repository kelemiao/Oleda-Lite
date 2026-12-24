package cn.oleda.find.resources;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReleaseDeltaTest {
    @Test void signedDescriptorIsImmutableAndBoundToFullCipherAndTarget() throws Exception {
        var sources = new ArrayList<>();
        sources.add(source("Oleda", url("1.2.70")));
        Object delta = descriptor("oleda-copy-add-v1", 200, 300, 180,
                "a".repeat(64), "1.2.70", sources);
        sources.clear();
        List<?> retained = (List<?>) delta.getClass().getMethod("sources").invoke(delta);
        assertEquals(1, retained.size());
        assertThrows(UnsupportedOperationException.class, retained::clear);
        assertTrue(matches(delta, "1.2.70", "a".repeat(64), 200));
        assertFalse(matches(delta, "1.2.71", "a".repeat(64), 200));
        assertFalse(matches(delta, "1.2.70", "b".repeat(64), 200));
        assertFalse(matches(delta, "1.2.70", "a".repeat(64), 179));
    }

    @Test void descriptorRejectsUnboundedSizesUnsupportedCodecAndWrongTargetSource() throws Exception {
        List<?> sources = List.of(source("Oleda", url("1.2.70")));
        assertRejected(() -> descriptor("unknown", 200, 300, 180, "a".repeat(64), "1.2.70", sources));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 0, 300, 180, "a".repeat(64), "1.2.70", sources));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, 128L * 1024 * 1024 + 1,
                180, "a".repeat(64), "1.2.70", sources));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, 300, 0, "a".repeat(64), "1.2.70", sources));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, 300, 180, "a".repeat(64), "1.2.71", sources));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, 300, 180, "bad", "1.2.70", sources));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, 300, 180, "a".repeat(64), "1.2.70",
                List.of(source("evil", "https://example.com/client-releases/Oleda-Versionpack-1.2.70.oledadeltaenc"))));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, 300, 180, "a".repeat(64), "1.2.70",
                List.of(source("Oleda", url("1.2.70").replace(".oledadeltaenc", ".jar")))));
    }

    @Test void deltaMustBeSmallerThanBothFullAndTargetAndRepresentChangedBytes() throws Exception {
        List<?> sources = List.of(source("Oleda", url("1.2.70")));
        Object delta = descriptor("oleda-copy-add-v1", 200, 300, 180, "a".repeat(64), "1.2.70", sources);
        assertFalse(matches(delta, "1.2.70", "a".repeat(64), 180), "equal-size encrypted delta is not useful");
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, 300, 96, "a".repeat(64), "1.2.70", sources));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, 300, 300, "a".repeat(64), "1.2.70", sources));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, "b".repeat(64), 300, "b".repeat(64),
                180, "d".repeat(64), "a".repeat(64), "1.2.70", sources));
    }

    @Test void sourceNamesMatchServerLimitsAndQueryStringsCannotChangeAuthorizedSource() throws Exception {
        Object accepted = descriptor("oleda-copy-add-v1", 200, 300, 180, "a".repeat(64), "1.2.70",
                List.of(source("x".repeat(64), url("1.2.70"))));
        assertNotNull(accepted);
        assertRejected(() -> source("x".repeat(65), url("1.2.70")));
        assertRejected(() -> descriptor("oleda-copy-add-v1", 200, 300, 180, "a".repeat(64), "1.2.70",
                List.of(source("Oleda", url("1.2.70") + "?replacement=1"))));
    }

    static Class<?> requiredClass(String name) {
        Class<?> type = null;
        try { type = Class.forName("cn.oleda.find.resources." + name); }
        catch (ClassNotFoundException ignored) {}
        assertNotNull(type, name + " production support is required");
        return type;
    }

    static Object source(String name, String url) throws Exception {
        return requiredClass("ReleaseDelta$Source").getConstructor(String.class, URI.class)
                .newInstance(name, URI.create(url));
    }

    static Object descriptor(String codec, long baseBytes, long targetBytes, long patchBytes,
                             String fullSha, String version, List<?> sources) throws Exception {
        return descriptor(codec, baseBytes, "b".repeat(64), targetBytes, "c".repeat(64),
                patchBytes, "d".repeat(64), fullSha, version, sources);
    }

    static Object descriptor(String codec, long baseBytes, String baseSha, long targetBytes,
                             String targetSha, long patchBytes, String patchSha,
                             String fullSha, String version, List<?> sources) throws Exception {
        return requiredClass("ReleaseDelta").getConstructor(String.class, String.class, long.class,
                        String.class, long.class, String.class, long.class, List.class, String.class, String.class)
                .newInstance(codec, baseSha, baseBytes, targetSha, targetBytes, patchSha, patchBytes,
                        sources, fullSha, version);
    }

    private static boolean matches(Object delta, String version, String sha, long bytes) throws Exception {
        return (boolean) delta.getClass().getMethod("matches", String.class, String.class, long.class)
                .invoke(delta, version, sha, bytes);
    }

    static String url(String version) {
        return "https://edge.olela.online/client-releases/Oleda-Versionpack-" + version + ".oledadeltaenc";
    }

    private static void assertRejected(Throwing action) {
        var thrown = assertThrows(InvocationTargetException.class, action::run);
        assertInstanceOf(IllegalArgumentException.class, thrown.getCause());
    }

    private interface Throwing { void run() throws Exception; }
}
