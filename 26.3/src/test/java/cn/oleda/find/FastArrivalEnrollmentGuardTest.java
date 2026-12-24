package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FastArrivalEnrollmentGuardTest {
    @Test
    void acceptsOnlyTheCurrentEnrollmentGenerationAndIdentity() {
        assertTrue(FastArrivalEnrollmentGuard.acceptsResponse(
                12L, 12L, "uuid-a", "uuid-a", "Alice", "Alice"));
        assertFalse(FastArrivalEnrollmentGuard.acceptsResponse(
                11L, 12L, "uuid-a", "uuid-a", "Alice", "Alice"),
                "迟到回调不得跨代际落盘");
        assertFalse(FastArrivalEnrollmentGuard.acceptsResponse(
                12L, 12L, "uuid-a", "uuid-b", "Alice", "Alice"),
                "换账号后旧账号回调必须丢弃");
        assertFalse(FastArrivalEnrollmentGuard.acceptsResponse(
                12L, 12L, "uuid-a", "uuid-a", "Alice", "Bob"),
                "同名不足以为凭，玩家名与 UUID 都必须匹配");
    }

    @Test
    void persistedKeyRequiresAnExplicitOwnerMatch() {
        assertTrue(FastArrivalEnrollmentGuard.keyBelongsTo("uuid-a", "uuid-a"));
        assertFalse(FastArrivalEnrollmentGuard.keyBelongsTo("", "uuid-a"));
        assertFalse(FastArrivalEnrollmentGuard.keyBelongsTo("uuid-a", "uuid-b"));
        assertFalse(FastArrivalEnrollmentGuard.keyBelongsTo("uuid-a", null));
    }
}
