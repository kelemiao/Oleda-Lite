package cn.oleda.find.town;

import cn.oleda.find.localflight.TransitEnclosure;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * Background enclosure probe for a successful manual town teleport.
 *
 * <p>The scanner is deliberately independent from LocalFlightManager. It proves
 * the standing position after a real /home or third-party /phome command. A
 * takeoff-search miss alone is not evidence; only TransitEnclosure's continuous
 * solid shell is accepted.</p>
 */
public final class TransitEnclosureScanner {
    private static final long SLICE_MS = 4L;
    private static final int CELL_LIMIT = 32_000;
    private static final int RADIUS = 48;
    /** Long enough for the 32k-cell shell proof without holding the scan forever. */
    private static final long SCAN_TTL_MS = 30_000L;

    private static Kind kind = Kind.NONE;
    private static String command = "";
    private static String name = "";
    private static long armedAt;
    private static BlockPos firstFeet;
    private static TransitEnclosure probe;

    private TransitEnclosureScanner() {}

    private enum Kind { NONE, HOME, THIRD_PARTY_PHOME }

    public enum Action { AUTO_BLACKLIST, REPORT_ONLY }

    public static void arm(String armedKind, String armedCommand, String armedName) {
        if (!"home".equals(armedKind) && !"phome".equals(armedKind)) return;
        kind = "home".equals(armedKind) ? Kind.HOME : Kind.THIRD_PARTY_PHOME;
        command = armedCommand == null ? "" : armedCommand.trim();
        name = armedName == null ? "" : armedName.trim();
        armedAt = System.currentTimeMillis();
        firstFeet = null;
        probe = null;
        System.out.println("[Oleda][transit] 手动落地封闭检测布防: /" + command);
    }

    public static boolean busy() {
        return kind != Kind.NONE;
    }

    public static void tick(Minecraft mc) {
        if (kind == Kind.NONE) return;
        LocalPlayer p = mc == null ? null : mc.player;
        if (p == null || mc.level == null) {
            reset();
            return;
        }
        long elapsed = System.currentTimeMillis() - armedAt;
        if (elapsed > SCAN_TTL_MS) {
            System.out.println("[Oleda][transit] 手动落地封闭检测超时: /" + command
                    + " elapsed=" + elapsed + "ms");
            reset();
            return;
        }
        BlockPos feet = p.blockPosition();
        if (firstFeet == null) firstFeet = feet.immutable();
        if (feet.distSqr(firstFeet) > 1.0) {
            System.out.println("[Oleda][transit] 手动落地封闭检测取消(落点移动): /" + command);
            reset();
            return;
        }
        if (!p.onGround()) return;
        if (probe == null) {
            probe = new TransitEnclosure(feet, CELL_LIMIT, RADIUS);
            System.out.println("[Oleda][transit] 手动落地封闭检测开始: /" + command
                    + " feet=" + feet.toShortString());
        }
        TransitEnclosure.Result result = probe.step(mc.level, System.currentTimeMillis() + SLICE_MS);
        if (result == TransitEnclosure.Result.PENDING) return;
        if (result == TransitEnclosure.Result.ENCLOSED) {
            System.out.println("[Oleda][transit] 手动落地封闭检测确认: /" + command);
            confirmEnclosed(mc, p);
        } else {
            System.out.println("[Oleda][transit] 手动落地封闭检测未证明全封闭: /" + command
                    + " result=" + result + " elapsed=" + elapsed + "ms");
        }
        reset();
    }

    private static void confirmEnclosed(Minecraft mc, LocalPlayer p) {
        if (kind == Kind.HOME) {
            if (TownPoints.markClosedHome(command)) {
                say(mc, "§e[本地飞行] /" + command + " 已确认封闭，已自动列入个人 home 中转黑名单，可在设置解除");
            }
            return;
        }

        String pointKey = TownPoints.registeredCloudPointKey("phome", command);
        TownPoints.enqueueEnclosureReport("phome", pointKey, command,
                p.getX(), p.getY(), p.getZ(), TownCommandWatcher.dimOf(mc.level));
        if (!pointKey.isEmpty()) {
            say(mc, "§e[本地飞行] 登记点位 /" + command + " 已确认封闭，已上报服务器待管理员确认");
            return;
        }
        if (!TownPoints.markClosedTownPoint(command)) return;
        say(mc, "§e[本地飞行] 第三方 phome /" + command + " 已确认封闭，已自动拉黑并上报服务器");
    }

    private static void reset() {
        kind = Kind.NONE;
        command = "";
        name = "";
        armedAt = 0;
        firstFeet = null;
        probe = null;
    }

    private static void say(Minecraft mc, String text) {
        if (mc.player != null) {
            mc.player.displayClientMessage(cn.oleda.find.HudText.component(
                    Component.literal(text)), false);
        }
    }
}
