package cn.oleda.find;

import java.util.Optional;

/** Parses coordinate and player teleport commands emitted by Xaero or typed by the player. */
public final class FastArrivalTpParser {
    private FastArrivalTpParser() { }
    public record Target(double x, double z) { }
    public record LocalTarget(double x, double y, double z) { }

    public static Optional<String> parsePlayer(String command) {
        String[] parts = tokens(command); int tp = teleportIndex(parts);
        if (tp < 0 || !(parts.length == tp + 2 || (parts.length == tp + 3 && parts[tp + 1].equalsIgnoreCase("@s")))) return Optional.empty();
        String name = parts[parts.length - 1];
        return name.matches("[A-Za-z0-9_]{3,16}") && !name.equalsIgnoreCase("@s") ? Optional.of(name) : Optional.empty();
    }
    public static Optional<Target> parse(String command) {
        String[] parts = tokens(command); int tp = teleportIndex(parts);
        if (!hasCoordinateShape(parts, tp)) return Optional.empty(); int offset = parts.length == tp + 5 ? 1 : 0;
        try { double x = Double.parseDouble(parts[tp + 1 + offset]); double y = Double.parseDouble(parts[tp + 2 + offset]); double z = Double.parseDouble(parts[tp + 3 + offset]); return finite(x, y, z) ? Optional.of(new Target(x, z)) : Optional.empty(); }
        catch (NumberFormatException ignored) { return Optional.empty(); }
    }
    public static Optional<Target> parse(String command, double originX, double originZ) {
        String[] parts = tokens(command); int tp = teleportIndex(parts);
        if (!hasCoordinateShape(parts, tp)) return Optional.empty(); int offset = parts.length == tp + 5 ? 1 : 0;
        try { double x = coordinate(parts[tp + 1 + offset], originX); double y = Double.parseDouble(parts[tp + 2 + offset]); double z = coordinate(parts[tp + 3 + offset], originZ); return finite(x, y, z) ? Optional.of(new Target(x, z)) : Optional.empty(); }
        catch (NumberFormatException ignored) { return Optional.empty(); }
    }
    public static Optional<LocalTarget> parseLocal(String command, double originX, double originY, double originZ) {
        return parseLocal(command, originX, originY, originZ, null);
    }

    /** selfName = 本地玩家名(可空)。接受 "tp <自己|@s|@p> x y z" 形态——
     *  VoxelMap 默认传送模板("tp %p %x %y %z",2026-09-19 适配)与玩家手输的自传送都长这样;
     *  非本玩家的名字不认(不劫持玩家→玩家的传送)。
     *  <b>originY 是 y 的 ~ 相对基准</b>——原版语义 ~ 相对玩家当前 y;写死 0 会把
     *  "/tp x ~ z"(保持高度)解析成 y=0,再被当作「指定 y 降落」上报(2026-09-21 核对整改)。 */
    public static Optional<LocalTarget> parseLocal(String command, double originX, double originY, double originZ, String selfName) {
        String[] parts = tokens(command); int tp = teleportIndex(parts);
        if (!hasCoordinateShape(parts, tp, selfName)) return Optional.empty(); int offset = parts.length == tp + 5 ? 1 : 0;
        try { double x = coordinate(parts[tp + 1 + offset], originX); double y = coordinate(parts[tp + 2 + offset], originY); double z = coordinate(parts[tp + 3 + offset], originZ); return finite(x, y, z) ? Optional.of(new LocalTarget(x, y, z)) : Optional.empty(); }
        catch (NumberFormatException ignored) { return Optional.empty(); }
    }
    private static boolean hasCoordinateShape(String[] parts, int tp) { return hasCoordinateShape(parts, tp, null); }
    private static boolean hasCoordinateShape(String[] parts, int tp, String selfName) {
        if (tp < 0) return false;
        if (parts.length == tp + 4) return true;
        if (parts.length != tp + 5) return false;
        String who = parts[tp + 1];
        return who.equalsIgnoreCase("@s") || who.equalsIgnoreCase("@p")
                || (selfName != null && !selfName.isEmpty() && who.equalsIgnoreCase(selfName));
    }
    private static boolean finite(double x, double y, double z) { return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z); }
    private static double coordinate(String value, double origin) { if (!value.startsWith("~")) return Double.parseDouble(value); String suffix = value.substring(1); return origin + (suffix.isEmpty() ? 0.0 : Double.parseDouble(suffix)); }
    private static String[] tokens(String command) { if (command == null) return new String[0]; String s = command.trim(); if (s.startsWith("/")) s = s.substring(1).trim(); return s.isEmpty() ? new String[0] : s.split("\\s+"); }
    private static int teleportIndex(String[] parts) {
        if (parts.length == 0) return -1;
        if (parts[0].equalsIgnoreCase("tp") || parts[0].equalsIgnoreCase("teleport")) return 0;
        for (int i = 1; i < parts.length; i++) {
            if (parts[i].equalsIgnoreCase("run") && i + 1 < parts.length && (parts[i + 1].equalsIgnoreCase("tp") || parts[i + 1].equalsIgnoreCase("teleport"))) return i + 1;
        }
        return -1;
    }
}
