package cn.oleda.find.town;

import java.util.List;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.scores.PlayerTeam;

/**
 * 小镇归属识别（2026-09-24）。
 *
 * <p>用户口径：玩家在服务器里名字带小镇前缀（如椰汁橙 / 潮汐亭）。客户端能看到的
 * 「带前缀的名字」有几条路：玩家名本身、展示名（scoreboard 队伍前缀/后缀会拼进去）、
 * 队伍前缀与后缀文本。这里把四处拼成一个大字符串，用<b>云端下发的小镇名单</b>做包含匹配
 * —— 这既是「本地识别」，也天然完成了「云端数据校验」：名单里没有的名字不算数。
 *
 * <p>匹配取<b>最长命中</b>（"潮汐亭小镇" 命中 "潮汐亭"，而不是被更短的别名抢先）。
 * 手动配置（设置里的「我的小镇」）在 {@link TownPoints#town()} 里优先，不在本类处理。
 */
public final class TownDetect {

    private TownDetect() {}

    /**
     * 在**主线程**拼好「可能带小镇前缀」的文本（名字 / 展示名 / 队伍前缀·后缀）——
     * 玩家实体只能在主线程读，而同步应答在 HTTP 线程回来，所以先取文本、识别时纯字符串匹配。
     */
    public static String nameHint(LocalPlayer p) {
        if (p == null) return "";
        StringBuilder hay = new StringBuilder();
        hay.append(p.getName().getString()).append(" ");
        hay.append(p.getDisplayName().getString()).append(" ");
        PlayerTeam team = p.getTeam();
        if (team != null) {
            hay.append(team.getPlayerPrefix().getString()).append(" ");
            hay.append(team.getPlayerSuffix().getString()).append(" ");
        }
        return hay.toString();
    }

    /** @return 识别出的小镇名；识别不出返回空串。纯字符串处理，任何线程可调。 */
    public static String detect(String nameHint, List<String> knownTowns) {
        if (nameHint == null || nameHint.isEmpty() || knownTowns == null || knownTowns.isEmpty()) {
            return "";
        }
        String best = "";
        for (String town : knownTowns) {
            if (town == null || town.isBlank()) continue;
            if (nameHint.contains(town) && town.length() > best.length()) {
                best = town;
            }
        }
        return best;
    }
}
