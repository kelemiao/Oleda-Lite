package cn.oleda.find.town;

import cn.oleda.find.localflight.TransitEnclosure;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.function.Function;

import static cn.oleda.find.localflight.TransitEnclosure.Cell.OPEN;
import static cn.oleda.find.localflight.TransitEnclosure.Cell.SOLID;
import static org.junit.jupiter.api.Assertions.*;

class TransitEnclosureScannerTest {
    @Test void manualScanOnlyAcceptsAProvenSolidShell() {
        TransitEnclosure probe = new TransitEnclosure(new BlockPos(0, 10, 0), 1024, 16);
        assertEquals(TransitEnclosure.Result.ENCLOSED,
                probe.step(room(), Long.MAX_VALUE));
    }

    @Test void anOpeningOrUnknownTerrainNeverProvesEnclosure() {
        TransitEnclosure openTop = new TransitEnclosure(new BlockPos(0, 10, 0), 1024, 16);
        assertEquals(TransitEnclosure.Result.INCONCLUSIVE,
                openTop.step(p -> p.getY() == 11 ? OPEN : room().apply(p), Long.MAX_VALUE));
    }

    private static Function<BlockPos, TransitEnclosure.Cell> room() {
        return p -> Math.abs(p.getX()) < 2 && Math.abs(p.getZ()) < 2 && Math.abs(p.getY() - 10) < 2
                ? OPEN : SOLID;
    }
}
