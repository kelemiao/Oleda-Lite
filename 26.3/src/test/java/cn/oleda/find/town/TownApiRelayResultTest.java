package cn.oleda.find.town;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TownApiRelayResultTest {
    @Test
    void transientBusyDoesNotMarkThePointAsPermanentlyRejected() {
        JsonObject payload = new JsonObject();
        payload.addProperty("ok", false);
        payload.addProperty("text", "nk34 group busy, retry later");
        payload.addProperty("retryable", true);

        TownApi.RelayResult result = TownApi.parseRelayPayload(payload);

        assertFalse(result.confirmedRejection());
        assertTrue(result.retryable());
    }

    @Test
    void legacyRejectionRemainsTerminalWithoutTheNewFlag() {
        JsonObject payload = new JsonObject();
        payload.addProperty("ok", false);
        payload.addProperty("text", "该点只用于同维度 200 格内的步行直达");

        TownApi.RelayResult result = TownApi.parseRelayPayload(payload);

        assertTrue(result.confirmedRejection());
        assertFalse(result.retryable());
    }
}
