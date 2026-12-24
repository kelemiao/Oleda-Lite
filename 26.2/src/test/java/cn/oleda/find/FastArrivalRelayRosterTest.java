package cn.oleda.find;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FastArrivalRelayRosterTest {
    @Test
    void matchesWhicheverConfiguredRelayBotActuallySendsTheInvite() {
        String invite = "[TSL] OlelaNK3 请求你传送到他的位置。(60 秒内有效)";

        assertEquals("OlelaNK3", FastArrivalClient.matchingRelayBot(
                invite, List.of("OlelaNK2", "OlelaNK3", "OlelaNK4")));
    }

    @Test
    void doesNotTreatALongerPlayerNameAsAnOlelaBot() {
        String invite = "[TSL] OlelaNK30 请求你传送到他的位置。(60 秒内有效)";

        assertEquals("", FastArrivalClient.matchingRelayBot(
                invite, List.of("OlelaNK", "OlelaNK3")));
    }
}
