package cn.oleda.find.localflight;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class VerticalTakeoffTest {
    @Test void correctionIsBoundedAndDoesNotPushAwayFromScannedColumn() {
        for (double d = -2; d <= 2; d += .01) {
            double v = VerticalTakeoff.correction(d);
            assertTrue(Math.abs(v) <= .08);
            assertTrue(v * d >= 0);
            assertTrue(Math.abs(v) <= Math.abs(d));
        }
        assertEquals(0, VerticalTakeoff.correction(0));
    }
}
