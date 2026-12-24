package cn.oleda.find.localflight;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

/** r22p1 只读采样。每趟独立缓冲，时间取控制器传给 CruiseMetrics 的同一个 now。 */
final class FlightProbe {
    static final int BATCH_SIZE = 20;
    private JsonArray samples = new JsonArray();
    private int count;
    String blocked;

    static JsonObject settings(FlightParams params) {
        JsonObject o = new JsonObject();
        o.addProperty("takeoff_ms", params.takeoffHoldMs);
        o.addProperty("margin", params.ascentStopMarginBlocks);
        o.addProperty("band", params.cruiseBandBlocks);
        o.addProperty("hold_ms", params.riptideHoldMs);
        o.addProperty("interval_ms", params.cruiseKickIntervalMs);
        o.addProperty("burst", CruiseKickBurst.ENABLED);
        o.addProperty("burst_hold_ms", CruiseKickBurst.HOLD_MS);
        o.addProperty("burst_interval_ms", CruiseKickBurst.IVL_MS);
        o.addProperty("burst_repeat_ms", CruiseKickBurst.REPEAT_MS);
        o.addProperty("burst_reduced_ms", CruiseKickBurst.REDUCED_MS);
        o.addProperty("trial_start_mps", CruiseKickBurst.TRIAL_START_MPS);
        o.addProperty("trial_height_error", CruiseKickBurst.TRIAL_HEIGHT_ERROR);
        o.addProperty("trial_min_distance", CruiseKickBurst.TRIAL_MIN_DISTANCE);
        o.addProperty("trial_window_ms", CruiseKickBurst.TRIAL_WINDOW_MS);
        o.addProperty("trial_late_hold_ms", CruiseKickBurst.Trial.LATE.holdMs);
        o.addProperty("entry_lead_ticks", TakeoffChargeGate.ENTRY_LEAD_TICKS);
        o.addProperty("gate_cap", CruiseKickGate.LANDING_MAX_MPS);
        o.addProperty("pitch", round(Math.toDegrees(params.cruisePitchRad)));
        o.addProperty("release_pitch", params.kickReleasePitchDeg);
        o.addProperty("dive_below", params.cruiseDiveBelowMps);
        o.addProperty("dive_pitch", params.cruiseDivePitchDeg);
        o.addProperty("assist_target", params.cruiseAssistTarget);
        o.addProperty("assist_rate", params.cruiseAssistRate);
        o.addProperty("coast_floor", params.cruiseCoastFloor);
        o.addProperty("override_pct", params.maxCruiseOverridePercent);
        return o;
    }

    static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    static void velocity(JsonObject row, String prefix, Vec3 velocity) {
        row.addProperty(prefix + "hv", round(Math.hypot(velocity.x, velocity.z) * 20.0));
        row.addProperty(prefix + "vy", round(velocity.y * 20.0));
    }

    static JsonObject release(long now, LocalPlayer player, String stage, boolean completed,
                              int itemTicks, long holdMs, boolean burst, int pending) {
        if (!FlightTelemetry.probeEnabled()) return null;
        try {
            JsonObject o = new JsonObject();
            o.addProperty("at", now);
            o.addProperty("tick", player.tickCount);
            o.addProperty("stage", stage);
            o.addProperty("completed", completed);
            o.addProperty("use_ticks", itemTicks);
            o.addProperty("hold_ms", holdMs);
            o.addProperty("pitch", round(player.getXRot()));
            o.addProperty("burst", burst);
            o.addProperty("pending_before", pending);
            velocity(o, "", player.getDeltaMovement());
            return o;
        } catch (Throwable ignored) {
            return null;
        }
    }

    void tick(long now, LocalPlayer player, String stage, double speedMps, double distance, int targetY,
              int kick, long chargeAt, long holdMs, int pending, int limit, FlightParams params) {
        try {
            JsonObject row = new JsonObject();
            row.addProperty("at", now);
            row.addProperty("tick", player.tickCount);
            row.addProperty("stage", stage);
            row.addProperty("hv", round(speedMps));
            double vy = player.getDeltaMovement().y;
            row.addProperty("vy", round(vy * 20.0));
            row.addProperty("y", round(player.getY()));
            row.addProperty("target_y", targetY);
            row.addProperty("dist", round(distance));
            row.addProperty("pitch", round(player.getXRot()));
            row.addProperty("n", kick);
            row.addProperty("ff", player.isFallFlying());
            row.addProperty("spin", player.isAutoSpinAttack());
            row.addProperty("use_ticks", player.getTicksUsingItem());
            if (chargeAt >= 0) {
                row.addProperty("charge_ms", now - chargeAt);
                row.addProperty("hold_ms", holdMs);
            }
            if (blocked != null) row.addProperty("blocked", blocked);
            if (stage.equals("ascend")) {
                int ticks = (int) Math.ceil((long) params.takeoffHoldMs / 50.0);
                row.addProperty("coast_y", round(player.getY() + TakeoffChargeGate.projectedRise(vy, -1)));
                row.addProperty("extra_y", round(player.getY() + TakeoffChargeGate.projectedRise(vy, ticks)));
            } else {
                row.addProperty("pending", pending);
                row.addProperty("limit", limit);
            }
            JsonObject batch = add(row, stage.equals("exit"));
            if (batch != null) FlightTelemetry.probeTicks(batch);
        } catch (Throwable ignored) {
            // 观测异常不参与飞行决策。
        }
    }

    JsonObject add(JsonObject row, boolean last) {
        samples.add(row);
        count++;
        return last || samples.size() >= BATCH_SIZE ? drain() : null;
    }

    JsonObject drain() {
        if (samples.isEmpty()) return null;
        JsonObject batch = new JsonObject();
        batch.addProperty("first", count - samples.size() + 1);
        batch.add("ticks", samples);
        samples = new JsonArray();
        return batch;
    }
}
