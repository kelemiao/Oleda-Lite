package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class FastArrivalPhaseTest {
    @Test
    void mapsBotFlightActivityToChineseStatus() {
        assertEquals("正在飞行", FastArrivalPhase.label("cruise", "moving"));
        assertEquals("正在补给", FastArrivalPhase.label("resupply", "moving"));
        assertEquals("Bot 已到位，等待确认", FastArrivalPhase.label(null, "awaiting_accept"));
        assertEquals("正在检查装备", FastArrivalPhase.label("verify", "moving"));
        assertEquals("正在领取烟花", FastArrivalPhase.activityLabel("collecting"));
        assertEquals("正在地面寻路", FastArrivalPhase.activityLabel("ground_pathfinding"));
    }
}
