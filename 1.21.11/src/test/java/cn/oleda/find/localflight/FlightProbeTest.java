package cn.oleda.find.localflight;

import com.google.gson.JsonObject;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class FlightProbeTest {
    @Test
    void fullBatchAndExitTailKeepTheirOwnRowsAndContinuousIndices() {
        FlightProbe probe = new FlightProbe();
        for (int tick = 1; tick < FlightProbe.BATCH_SIZE; tick++) {
            assertNull(probe.add(new JsonObject(), false));
        }
        JsonObject first = probe.add(new JsonObject(), false);
        JsonObject exit = new JsonObject();
        exit.addProperty("stage", "exit");
        JsonObject tail = probe.add(exit, true);
        assertEquals(1, first.get("first").getAsInt());
        assertEquals(FlightProbe.BATCH_SIZE, first.getAsJsonArray("ticks").size());
        assertEquals(FlightProbe.BATCH_SIZE + 1, tail.get("first").getAsInt());
        assertEquals(exit, tail.getAsJsonArray("ticks").get(0));
        assertNull(probe.drain());
    }

    @Test
    void abortFlushesOnceAndNextFlightStartsAtOne() {
        for (int flight = 0; flight < 6; flight++) {
            FlightProbe probe = new FlightProbe();
            assertNull(probe.add(new JsonObject(), false));
            assertEquals(1, probe.drain().get("first").getAsInt());
            assertNull(probe.drain());
        }
    }

    @Test
    void motionAndCorrectionUseSameUnitsWithSignedVerticalSpeed() {
        JsonObject row = new JsonObject();
        FlightProbe.velocity(row, "before_", new Vec3(-9, -0.25, 12));
        FlightProbe.velocity(row, "after_", Vec3.ZERO);
        assertEquals(300, row.get("before_hv").getAsDouble());
        assertEquals(-5, row.get("before_vy").getAsDouble());
        assertEquals(0, row.get("after_hv").getAsDouble());
    }
}
