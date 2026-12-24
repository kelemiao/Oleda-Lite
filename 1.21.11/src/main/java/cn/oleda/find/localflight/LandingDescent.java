package cn.oleda.find.localflight;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

/** The same fast descent, clearance guard and server backoff for ordinary and emergency landings. */
final class LandingDescent {
    private int step;
    private long sampledAt;
    private double sampledY = Double.NaN;
    private double alignmentY = Double.NaN;

    void reset() {
        step = 0;
        sampledAt = 0;
        sampledY = Double.NaN;
        alignmentY = Double.NaN;
    }

    int step() { return step; }

    static boolean needsAlignment(double horizontal) {
        return horizontal > 1.5;
    }

    double speed(FlightParams par, double dy, double gap, boolean gliding) {
        double requested = dy > par.descendFastThreshold ? par.descendFastSpeed
                : dy > par.descendMidThreshold ? par.descendMidSpeed : par.descendSlowSpeed;
        if (step > 0) requested = Math.min(requested, step == 1 ? par.descendMidSpeed : par.descendSlowSpeed);
        return safeSpeed(requested, gap, dy, par.descendSlowSpeed, par.descendMidThreshold, gliding);
    }

    static double safeSpeed(double requested, double gap, double dy,
            double slowSpeed, double midThreshold, boolean gliding) {
        double speed = Math.max(0, requested);
        if (Double.isFinite(gap)) speed = Math.min(speed, Math.max(.25, gap - .75));
        if (dy <= 3) speed = Math.min(speed, Math.min(.25, Math.max(0, slowSpeed)));
        if (!gliding && speed > midThreshold) speed = Math.min(speed, Math.max(0, slowSpeed));
        return speed;
    }

    /** Real elapsed seconds, rather than treating a one-second sample as a single tick. */
    double observe(FlightParams par, long now, double y, double requested) {
        if (sampledAt != 0 && now - sampledAt < 1000) return Double.NaN;
        double actual = Double.isNaN(sampledY) ? Double.NaN
                : (sampledY - y) * 1000.0 / Math.max(1, now - sampledAt);
        if (Double.isFinite(actual) && requested > par.descendSlowSpeed
                && actual < requested * .88 * 20 * .35) step = Math.min(2, step + 1);
        sampledAt = now;
        sampledY = y;
        return actual;
    }

    void tick(Minecraft mc, LocalPlayer player, BlockPos landing, FlightParams par) {
        // The controller's grounded timer decides arrival/walking; never lift it back into the air.
        if (player.onGround()) return;
        double dx = landing.getX() + .5 - player.getX();
        double dz = landing.getZ() + .5 - player.getZ();
        double horizontal = Math.hypot(dx, dz);
        if (needsAlignment(horizontal)) {
            // Normal approach already aligns; emergencies can begin far from the safe platform.
            // Cross the unverified columns at this height before descending over the verified one.
            if (Double.isNaN(alignmentY)) {
                alignmentY = Math.max(player.getY(), landing.getY() + 3.0);
                sampledAt = 0;
                sampledY = Double.NaN;
            }
            double speed = Math.min(par.fineMaxSpeed, Math.max(.25, horizontal * par.fineGain));
            double vy = Math.max(-par.verticalCap, Math.min(par.verticalCap, (alignmentY - player.getY()) * .12));
            player.setYRot((float) Math.toDegrees(Math.atan2(-dx, dz)));
            player.setXRot(0);
            player.setDeltaMovement(dx / horizontal * speed, vy, dz / horizontal * speed);
            return;
        }
        alignmentY = Double.NaN;
        double gap = groundGapBelow(mc, player);
        double down = speed(par, Math.min(player.getY() - landing.getY(), gap), gap, player.isFallFlying());
        double xz = horizontal > .05 ? Math.min(par.descendXzMax, horizontal * par.descendXzGain) : 0;
        double vyBefore = player.getDeltaMovement().y;
        if (horizontal > 1e-4) player.setYRot((float) Math.toDegrees(Math.atan2(-dx, dz)));
        player.setXRot(0);
        player.setDeltaMovement(horizontal > 1e-4 ? dx / horizontal * xz : 0, -down,
                horizontal > 1e-4 ? dz / horizontal * xz : 0);
        long now = System.currentTimeMillis();
        if (sampledAt == 0 || now - sampledAt >= 1000) {
            double actual = observe(par, now, player.getY(), down);
            System.out.printf(java.util.Locale.ROOT,
                    "[Oleda][flight] 下降中: y=%.1f 净空=%.1f 指令=%.2f 写前vy=%.2f 实测%.1f格/s 水平偏移=%.1f 档=%d%n",
                    player.getY(), gap, down, vyBefore, actual, horizontal, step);
        }
    }

    /** 3x3 clearance protects lateral drift into adjacent roofs; open space returns 64. */
    static double groundGapBelow(Minecraft mc, LocalPlayer player) {
        if (mc.level == null) return 64;
        int x = Mth.floor(player.getX()), z = Mth.floor(player.getZ()), feet = Mth.floor(player.getY());
        int min = Math.max(mc.level.getMinY(), feet - 24);
        double best = 64;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if ((dx | dz) != 0 && collision(mc, x + dx, feet, z + dz)) return 0;
            for (int y = feet - 1; y >= min; y--) {
                if (!collision(mc, x + dx, y, z + dz)) continue;
                best = Math.min(best, player.getY() - (y + 1));
                break;
            }
        }
        return best;
    }

    private static boolean collision(Minecraft mc, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        return !mc.level.getBlockState(pos).getCollisionShape(mc.level, pos).isEmpty();
    }
}
