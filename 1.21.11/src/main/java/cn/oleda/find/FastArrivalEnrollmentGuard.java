package cn.oleda.find;

import java.util.Objects;

/** Pure identity checks used by asynchronous key enrollment callbacks. */
final class FastArrivalEnrollmentGuard {
    private FastArrivalEnrollmentGuard() {}

    static boolean acceptsResponse(long responseGeneration, long currentGeneration,
            String responseUuid, String currentUuid,
            String responsePlayer, String currentPlayer) {
        return responseGeneration == currentGeneration
                && keyBelongsTo(responseUuid, currentUuid)
                && responsePlayer != null
                && responsePlayer.equalsIgnoreCase(currentPlayer);
    }

    static boolean keyBelongsTo(String ownerUuid, String currentUuid) {
        return ownerUuid != null && !ownerUuid.isBlank()
                && currentUuid != null && !currentUuid.isBlank()
                && Objects.equals(ownerUuid, currentUuid);
    }
}
