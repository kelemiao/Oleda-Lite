package cn.oleda.find.localflight;

import cn.oleda.find.town.TownTransitPlanner;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PreTransitRetriesTest {
    @Test
    void confirmedRelayRejectionFallsBackToTheNextNearestPlayerPoint() {
        var retries = new PreTransitRetries(3);
        var bot = new TownTransitPlanner.Candidate("relay:nk34:near", "bot", 100, 64, 0,
                "the_nether", 5, 100);
        var town = new TownTransitPlanner.Candidate("phome own-town", "town", 120, 64, 0,
                "the_nether", 15, 120);
        var home = new TownTransitPlanner.Candidate("home backup", "home", 140, 64, 0,
                "the_nether", 35, 140);
        var points = List.of(home, town, bot);
        assertEquals(bot, nearest(retries, points));
        assertTrue(retries.failed(bot.command(), true));
        assertEquals(town, nearest(retries, points));
        assertTrue(retries.failed(town.command(), true));
        assertEquals(home, nearest(retries, points));
        assertFalse(retries.failed(home.command(), true), "three failed points end this attempt");
        assertNull(nearest(retries, points));
    }

    @Test
    void uncertainHttpOutcomeDoesNotDispatchAnotherBot() {
        var retries = new PreTransitRetries(3);
        assertFalse(retries.failed("relay:nk34:near", false));
        assertEquals(0, retries.failures());
    }

    @Test
    void aNewFlightDoesNotInheritTemporaryBotRejections() {
        var retries = new PreTransitRetries(3);
        retries.failed("relay:busy", true);
        retries.clear();
        var point = new TownTransitPlanner.Candidate("relay:busy", "bot", 0, 64, 0,
                "the_nether", 0, 100);
        assertEquals(point, nearest(retries, List.of(point)));
    }

    private static TownTransitPlanner.Candidate nearest(PreTransitRetries retries,
            List<TownTransitPlanner.Candidate> points) {
        return TownTransitPlanner.plan(retries.remaining(points), List.of(), 105, 0, 64,
                "the_nether", 5, true).teleport();
    }
}
