package cn.oleda.find;

/** Stable client-side labels for server and bot transit phases. */
public final class FastArrivalPhase {
    private FastArrivalPhase() { }

    public static String label(String phase, String status) {
        String value = phase == null || phase.isBlank() ? status : phase;
        if (value == null || value.isBlank()) return "正在准备";
        return switch (value) {
            case "received", "queued" -> "正在准备";
            case "moving" -> "正在执行快速流程";
            case "planning" -> "正在规划路线";
            case "preparing" -> "正在准备";
            case "verify", "checking_equipment", "equipment_check" -> "正在检查装备";
            case "ground_pathfinding" -> "正在地面寻路";
            case "pathfinding", "navigate" -> "正在寻路";
            case "align" -> "正在对齐起飞";
            case "ascend" -> "正在起飞";
            case "cruise", "flying" -> "正在飞行";
            case "landing_scan" -> "正在扫描降落点";
            case "approach" -> "正在接近目标";
            case "descend" -> "正在降落";
            case "resupply" -> "正在补给";
            case "tpa_pending" -> "正在等待传送响应";
            case "rc_pending" -> "正在执行替换调度";
            case "transport_pending" -> "正在前往中转点";
            case "awaiting_accept" -> "Bot 已到位，等待确认";
            case "accepted" -> "已完成";
            case "rejected" -> "已拒绝";
            case "failed" -> "执行失败";
            case "expired" -> "请求已过期";
            default -> value;
        };
    }

    public static String activityLabel(String activity) {
        if (activity == null || activity.isBlank()) return "";
        return switch (activity) {
            case "preparing", "prepare", "received", "queued" -> "正在准备";
            case "verify", "checking_equipment", "equipment_check" -> "正在检查装备";
            case "pathfinding", "navigate", "ground_pathfinding" -> "正在地面寻路";
            case "planning" -> "正在规划路线";
            case "align" -> "正在对齐起飞";
            case "ascend", "takeoff" -> "正在起飞";
            case "cruise", "flying" -> "正在飞行";
            case "landing_scan", "scan_landing" -> "正在扫描降落点";
            case "approach" -> "正在接近目标";
            case "descend", "landing" -> "正在降落";
            case "collecting", "collect_fireworks" -> "正在领取烟花";
            case "crafting" -> "正在准备装备";
            case "supplying", "supply", "resupply" -> "正在补给";
            case "tpa_pending", "waiting_tpaccept", "awaiting_accept" -> "等待传送确认";
            case "transport_pending" -> "正在前往中转点";
            case "rc_pending" -> "正在执行替换调度";
            case "moving" -> "正在执行快速流程";
            default -> activity;
        };
    }
}
