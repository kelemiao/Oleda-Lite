package cn.oleda.find.localflight;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.function.Function;

import static cn.oleda.find.localflight.TransitEnclosure.Cell.*;
import static cn.oleda.find.localflight.TransitEnclosure.Result.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TransitEnclosureTest {
    @Test void exhaustsAClosedRoom() {
        assertEquals(ENCLOSED, probe(this::room, 64));
    }

    @Test void anOpeningAboveOrAcrossTheRoomPreventsProof() {
        assertEquals(INCONCLUSIVE, probe(p -> p.getX() == 0 && p.getZ() == 0 ? OPEN : room(p), 64));
        assertEquals(INCONCLUSIVE, probe(p -> p.getZ() == 0 && p.getY() == 10 ? OPEN : room(p), 64));
    }

    @Test void incompleteWorldDataAndSearchLimitPreventProof() {
        assertEquals(INCONCLUSIVE, probe(p -> p.getX() == 2 ? UNKNOWN : room(p), 64));
        assertEquals(INCONCLUSIVE, probe(this::room, 1));
    }

    private TransitEnclosure.Cell room(BlockPos p) {
        return Math.abs(p.getX()) < 2 && Math.abs(p.getZ()) < 2 && Math.abs(p.getY() - 10) < 2 ? OPEN : SOLID;
    }

    private static TransitEnclosure.Result probe(Function<BlockPos, TransitEnclosure.Cell> terrain, int limit) {
        var probe = new TransitEnclosure(new BlockPos(0, 10, 0), limit, 8);
        return probe.step(terrain, Long.MAX_VALUE);
    }
}
