package cn.oleda.find;

import cn.oleda.find.localflight.FlightEtaHistory;
import cn.oleda.find.localflight.FlightEtaModel;
import cn.oleda.find.localflight.FlightParams;
import cn.oleda.find.localflight.GearCheck;
import net.minecraft.client.Minecraft;

/**
 * Lite: whole-trip estimate shown on {@code /xfind 快速到达}.
 *
 * <p>Mirrors the full edition's {@code PgEta.quickArrivalSeconds}, minus the "who flies this
 * order" question: Lite always flies locally, so the only thing that picks the coefficient
 * set is whether this trip runs on a riptide trident or on fireworks.
 */
final class QuickEta {
    private QuickEta() {
    }

    /** Whole-trip seconds for a locally flown trip, or -1 when it cannot be estimated. */
    static double localSeconds(double dist) {
        try {
            Minecraft mc = Minecraft.getInstance();
            FindConfig cfg = OledaFind.config();
            if (mc == null || mc.player == null) return -1;
            FlightParams par = FlightParams.current();
            FlightEtaModel.Coefficients plain = FlightEtaModel.withCruise(
                    FlightEtaModel.fallback(par, true), 50.0);
            try {
                return FlightEtaModel.tripSeconds(dist, FlightEtaHistory.coefficients(localUsesRiptide(cfg, mc)));
            } catch (Throwable t) {
                return FlightEtaModel.tripSeconds(dist, plain);
            }
        } catch (Throwable t) {
            return -1;
        }
    }

    /** By gear: a trip that would run on fireworks takes the firework coefficients. */
    private static boolean localUsesRiptide(FindConfig cfg, Minecraft mc) {
        try {
            var gear = new GearCheck().check(mc.player, 1.0, cfg == null ? 0 : cfg.localFlightMode);
            return !gear.ok || !"firework".equals(gear.mode);
        } catch (Throwable t) {
            return true;
        }
    }
}
