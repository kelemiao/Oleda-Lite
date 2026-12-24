package cn.oleda.find.localflight;

/** Confirmed TSL command failures only: silence, invitations and player chat are not retry signals. */
final class DirectTransitRejection {
    private DirectTransitRejection() {}

    static boolean matches(String command, String message) {
        if (command == null || message == null) return false;
        String[] parts = command.trim().split("\\s+", 2);
        if (!java.util.Set.of("home", "phome", "ts").contains(parts[0])) return false;
        String text = message.replaceAll("§[0-9A-FK-ORa-fk-or]", "").trim();
        if (!text.startsWith("[TSL] ")) return false;
        text = text.substring(6).trim();
        String name = parts.length == 2 ? parts[1] : "";
        if (!name.isBlank()) {
            String kind = parts[0].equals("phome") ? "PHome" : "Home";
            if (text.equals("未找到" + kind + ": " + name)
                    || text.equals("未找到" + kind + ":" + name)) return true;
        }
        if (text.matches("(?:你|您)?(?:没有|无)权限(?:执行此命令|使用此命令|使用该传送点)[。！!]?")) return true;
        if (parts[0].equals("ts")) return java.util.Set.of("未加入小镇", "你还没有加入小镇", "小镇尚未设置传送点").contains(text);
        return parts[0].equals("home") && java.util.Set.of("你还没有设置家", "你没有设置家").contains(text);
    }
}
