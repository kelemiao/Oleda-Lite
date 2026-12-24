package cn.oleda.find;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 26.x: client chat must use the client system chat path (LocalPlayer.sendSystemMessage can drop feedback). */
class ClientFeedbackChannelTest {
    @Test
    void localFeedbackDoesNotEnterTheServerChatPermissionsPath() throws Exception {
        // Lite: the amber, selector and onboarding-chat-gate files are gone; the files that still
        // print to chat are checked here, and Lite never hides displayed chat.
        for (String file : new String[]{"FastArrivalClient.java", "FindCommands.java",
                "town/TransitEnclosureScanner.java", "localflight/LocalFlightManager.java", "OledaFind.java"}) {
            String source = Files.readString(Path.of("src/main/java/cn/oleda/find/" + file));
            assertFalse(source.contains(".sendSystemMessage("), file);
            assertTrue(source.contains(".gui.hud.getChat().addClientSystemMessage("), file);
        }
        assertTrue(Files.readString(Path.of("src/main/java/cn/oleda/find/onboarding/ClientAccess.java"))
                .contains("public static boolean allowDisplayedChat()"));
    }
}
