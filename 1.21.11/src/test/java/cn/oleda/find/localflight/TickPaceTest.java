package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class TickPaceTest {

    private static final long MS = 1_000_000L;

    @Test
    void nothingToReportBeforeTwoTicks() {
        TickPace pace = new TickPace();
        pace.onTickStart(1_000 * MS);
        assertNull(pace.sample());
    }

    @Test
    void countsOnlyGapsShorterThanThePairLimit() {
        TickPace pace = new TickPace();
        pace.onTickStart(1_000 * MS);
        pace.onTickStart(1_050 * MS);
        pace.onTickStart(1_100 * MS);
        pace.onTickStart(1_144 * MS);
        pace.onTickStart(1_189 * MS);
        assertEquals("ticks=4 pairs=1 gmin=44 gmax=50 lt40=0 lt47=2 lt50=2 hitch=0", pace.sample());
    }

    @Test
    void samplingClearsTheWindow() {
        TickPace pace = new TickPace();
        pace.onTickStart(0L);
        pace.onTickStart(50 * MS);
        assertEquals("ticks=1 pairs=0 gmin=50 gmax=50 lt40=0 lt47=0 lt50=0 hitch=0", pace.sample());
        assertNull(pace.sample());
        pace.onTickStart(80 * MS);
        assertEquals("ticks=1 pairs=1 gmin=30 gmax=30 lt40=1 lt47=1 lt50=1 hitch=0", pace.sample());
    }

    @Test
    void shortGapsAreCountedInBucketsAndHitchesApart() {
        TickPace pace = new TickPace();
        long t = 1_000 * MS;
        pace.onTickStart(t);
        for (long gap : new long[] {39, 40, 46, 47, 49, 50, 69, 70}) {
            t += gap * MS;
            pace.onTickStart(t);
        }
        assertEquals("ticks=8 pairs=2 gmin=39 gmax=70 lt40=1 lt47=3 lt50=5 hitch=1", pace.sample());
        t += 50 * MS;
        pace.onTickStart(t);
        assertEquals("ticks=1 pairs=0 gmin=50 gmax=50 lt40=0 lt47=0 lt50=0 hitch=0", pace.sample());
    }

    @Test
    void recentGapsKeepTheLastTwelveOldestFirst() {
        TickPace pace = new TickPace();
        long t = 0L;
        pace.onTickStart(t);
        for (int i = 0; i < 12; i++) {
            t += 50 * MS;
            pace.onTickStart(t);
        }
        assertEquals("gap=50 pair_ago=-1 gaps=50,50,50,50,50,50,50,50,50,50,50,50", pace.mark(t));
        t += 12 * MS;
        pace.onTickStart(t);
        t += 50 * MS;
        pace.onTickStart(t);
        assertEquals("gap=50 pair_ago=50 gaps=50,50,50,50,50,50,50,50,50,50,12,50", pace.mark(t));
    }

    @Test
    void markReportsTheLastGapAndTheTimeSinceTheLastPair() {
        TickPace pace = new TickPace();
        pace.onTickStart(0L);
        pace.onTickStart(50 * MS);
        assertEquals("gap=50 pair_ago=-1 gaps=50", pace.mark(60 * MS));
        pace.onTickStart(90 * MS);
        assertEquals("gap=40 pair_ago=0 gaps=50,40", pace.mark(90 * MS));
        assertEquals("gap=40 pair_ago=5 gaps=50,40", pace.mark(95 * MS));
        pace.onTickStart(200 * MS);
        assertEquals("gap=110 pair_ago=110 gaps=50,40,110", pace.mark(200 * MS));
        assertEquals("gap=110 pair_ago=2000 gaps=50,40,110", pace.mark(90 * MS + 2_000_000_000L));
        assertEquals("gap=110 pair_ago=-1 gaps=50,40,110", pace.mark(90 * MS + 2_000_000_001L));
    }
}
