package cn.oleda.find.localflight;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class DirectTransitRejectionTest {
    @Test void onlyTheCurrentNamedHomeFailureConfirmsAReplan() {
        assertTrue(DirectTransitRejection.matches("phome (禁止删除)主城", "§c[TSL] 未找到PHome: (禁止删除)主城"));
        assertFalse(DirectTransitRejection.matches("phome 主城", "[TSL] 未找到PHome: 旧家"));
        assertTrue(DirectTransitRejection.matches("home backup", "[TSL] 未找到Home: backup"));
    }
    @Test void unrelatedChatRelayInvitesAndUncertainTimeoutsNeverReplan() {
        assertFalse(DirectTransitRejection.matches("phome A", "<Player> [TSL] 未找到PHome: A"));
        assertFalse(DirectTransitRejection.matches("relay:point", "[TSL] 未找到PHome: point"));
        assertFalse(DirectTransitRejection.matches("phome A", "[TSL] OlelaNK3 请求你传送到他的位置。"));
        assertFalse(DirectTransitRejection.matches("phome A", "[TSL] 传送中，请等待"));
        assertFalse(DirectTransitRejection.matches("phome A", "Connection timed out"));
    }
}
