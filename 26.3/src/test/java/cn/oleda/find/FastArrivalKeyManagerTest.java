package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FastArrivalKeyManagerTest {
    private final Map<Field, Object> saved = new LinkedHashMap<>();
    private boolean savedInflight;
    private int savedFailures;
    private long savedGeneration;

    @BeforeEach void resetState() throws Exception {
        savedInflight = inflight().get();
        savedFailures = failures().get();
        savedGeneration = generation().get();
        inflight().set(false);
        failures().set(0);
        generation().set(0L);
        set("key", null);
        set("kid", null);
        set("ownerUuid", null);
        set("ownerName", null);
        set("enrolling", false);
        set("awaitCodeDeadlineAt", 0L);
        set("wrapToken", null);
        set("enrollPlayer", null);
        set("enrollUuid", null);
        set("enrollGeneration", 0L);
        set("nextEnrollAllowedAt", 0L);
        set("enrollPhase", "等待申请服务器注册");
    }

    @AfterEach void restore() throws Exception {
        for (var entry : saved.entrySet()) entry.getKey().set(null, entry.getValue());
        saved.clear();
        inflight().set(savedInflight);
        failures().set(savedFailures);
        generation().set(savedGeneration);
    }

    @Test
    void identifiesOnlyServerEnrollmentWhispers() {
        assertTrue(FastArrivalKeyManager.isEnrollWhisper("OlelaNK 悄悄地对你说: 正在注册服务器 W4C6J6ES"));
        assertFalse(FastArrivalKeyManager.isEnrollWhisper("OlelaNK 悄悄地对你说: 你好"));
        assertFalse(FastArrivalKeyManager.isEnrollWhisper(null));
    }

    @Test
    void aBindCodeThatNeverArrivesFallsBackToRetry() throws Exception {
        set("enrolling", true);
        set("awaitCodeDeadlineAt", 1_000L);
        set("enrollPlayer", "kelemiao");
        set("enrollUuid", "uuid");

        assertFalse(FastArrivalKeyManager.expireAwaitingCode(999L), "not due yet");
        assertTrue((boolean) get("enrolling"), "still waiting inside the window");
        assertEquals(0, failures().get());

        assertTrue(FastArrivalKeyManager.expireAwaitingCode(1_000L), "due: fall back and retry");
        assertFalse((boolean) get("enrolling"), "the wait is abandoned");
        assertEquals(0L, (long) get("awaitCodeDeadlineAt"));
        assertEquals(null, get("enrollPlayer"));
        assertEquals(null, get("enrollUuid"));
        assertEquals(1, failures().get());
        assertEquals(21_000L, (long) get("nextEnrollAllowedAt"), "first retry after the normal 20 s backoff");
        assertEquals("等待私聊超时 · 20 秒后自动重试", get("enrollPhase"));

        assertFalse(FastArrivalKeyManager.expireAwaitingCode(99_999L), "nothing left to expire");
    }

    @Test
    void anEnrollOkStartsABoundedWaitForTheBindCode() throws Exception {
        set("enrolling", true);
        set("enrollGeneration", 3L);
        long before = System.currentTimeMillis();
        handleEnrollResponse(3L, 200);
        long deadline = (long) get("awaitCodeDeadlineAt");
        long after = System.currentTimeMillis();
        assertTrue(deadline >= before + 45_000L && deadline <= after + 45_000L, "deadline is 45 s from now");
        assertEquals("已申请注册 · 等待服务器私聊校验", get("enrollPhase"));
        assertTrue((boolean) get("enrolling"));
        assertFalse(inflight().get(), "the in-flight flag is released");
    }

    @Test
    void aLateEnrollOkDoesNotOverwriteAnInFlightConfirm() throws Exception {
        set("enrolling", true);
        set("enrollGeneration", 3L);
        set("wrapToken", "token");
        set("awaitCodeDeadlineAt", 0L);
        handleEnrollResponse(3L, 200);
        assertEquals("token", get("wrapToken"));
        assertEquals(0L, (long) get("awaitCodeDeadlineAt"), "no deadline while the confirm is already on its way");
        assertFalse(inflight().get());
    }

    @Test
    void retryCommandAbandonsAStuckWaitAndClearsTheBackoff() throws Exception {
        set("enrolling", true);
        set("awaitCodeDeadlineAt", System.currentTimeMillis() + 40_000L);
        set("enrollPlayer", "kelemiao");
        set("wrapToken", null);
        set("nextEnrollAllowedAt", System.currentTimeMillis() + 60_000L);

        FastArrivalKeyManager.retryInitialization();
        assertFalse((boolean) get("enrolling"), "/xfind 重试 leaves the waiting phase");
        assertEquals(0L, (long) get("awaitCodeDeadlineAt"));
        assertEquals(0L, (long) get("nextEnrollAllowedAt"), "the next tick enrolls immediately");
    }

    @Test
    void retryCommandDoesNotDiscardAnInFlightConfirm() throws Exception {
        set("enrolling", true);
        set("wrapToken", "token");
        set("awaitCodeDeadlineAt", 0L);
        set("nextEnrollAllowedAt", 123L);

        FastArrivalKeyManager.retryInitialization();
        assertTrue((boolean) get("enrolling"));
        assertEquals("token", get("wrapToken"));
        assertEquals(0L, (long) get("nextEnrollAllowedAt"));
    }

    @Test
    void leavingTheWorldDropsTheWaitButNotAnInFlightConfirm() throws Exception {
        set("enrolling", true);
        set("awaitCodeDeadlineAt", System.currentTimeMillis() + 40_000L);
        set("enrollPlayer", "kelemiao");
        set("enrollGeneration", 5L);
        generation().set(5L);

        FastArrivalKeyManager.onWorldLeft();
        assertFalse((boolean) get("enrolling"));
        assertEquals(0L, (long) get("awaitCodeDeadlineAt"));
        assertEquals(null, get("enrollPlayer"));
        assertNotEquals(5L, (long) get("enrollGeneration"), "in-flight enroll callbacks become stale");

        set("enrolling", true);
        set("wrapToken", "token");
        set("enrollGeneration", 7L);
        generation().set(7L);
        FastArrivalKeyManager.onWorldLeft();
        assertTrue((boolean) get("enrolling"));
        assertEquals("token", get("wrapToken"));
        assertEquals(7L, (long) get("enrollGeneration"));
    }

    private static void handleEnrollResponse(long generation, int status) throws Exception {
        Method m = FastArrivalKeyManager.class.getDeclaredMethod("handleEnrollResponse", long.class, int.class);
        m.setAccessible(true);
        m.invoke(null, generation, status);
    }

    private static AtomicBoolean inflight() throws Exception {
        return (AtomicBoolean) field("ENROLL_HTTP_INFLIGHT").get(null);
    }

    private static AtomicInteger failures() throws Exception {
        return (AtomicInteger) field("enrollFailures").get(null);
    }

    private static AtomicLong generation() throws Exception {
        return (AtomicLong) field("ENROLL_GENERATION").get(null);
    }

    private static Field field(String name) throws Exception {
        Field f = FastArrivalKeyManager.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private void set(String name, Object value) throws Exception {
        Field f = field(name);
        if (!saved.containsKey(f)) saved.put(f, f.get(null));
        f.set(null, value);
    }

    private static Object get(String name) throws Exception {
        return field(name).get(null);
    }
}
