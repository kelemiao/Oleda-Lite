package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import baritone.api.pathing.goals.GoalNear;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

class WalkGoalYTest {

    @Test
    void nearGoalIncludesTheRegisteredHeight() {
        BlockPos goalPos = new BlockPos(24, 72, -18);
        GoalNear goal = new GoalNear(goalPos, 2);

        assertEquals(72, goal.getGoalPos().getY());
        assertTrue(goal.isInGoal(24, 74, -18));
        assertFalse(goal.isInGoal(24, 69, -18));
    }
}
