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
                11L, 12L, "uuid-a", "uuid-a", "Alice", "Alice"));
        assertFalse(FastArrivalEnrollmentGuard.acceptsResponse(
                12L, 12L, "uuid-a", "uuid-b", "Alice", "Alice"));
        assertFalse(FastArrivalEnrollmentGuard.acceptsResponse(
                12L, 12L, "uuid-a", "uuid-a", "Alice", "Bob"));
    }

    @Test
    void persistedKeyRequiresAnExplicitOwnerMatch() {
        assertTrue(FastArrivalEnrollmentGuard.keyBelongsTo("uuid-a", "uuid-a"));
        assertFalse(FastArrivalEnrollmentGuard.keyBelongsTo("", "uuid-a"));
        assertFalse(FastArrivalEnrollmentGuard.keyBelongsTo("uuid-a", "uuid-b"));
        assertFalse(FastArrivalEnrollmentGuard.keyBelongsTo("uuid-a", null));
    }
}
