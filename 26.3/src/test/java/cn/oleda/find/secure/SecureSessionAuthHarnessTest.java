package cn.oleda.find.secure;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecureSessionAuthHarnessTest {
    @Test
    void singleplayerSessionRemainsBlockedByDefault() {
        assertFalse(SecureSession.sessionEnvironmentAllowed(true, false));
    }

    @Test
    void isolatedAuthHarnessCanOptInToSingleplayerSession() {
        assertTrue(SecureSession.sessionEnvironmentAllowed(true, true));
    }

    @Test
    void multiplayerSessionDoesNotDependOnTheHarnessFlag() {
        assertTrue(SecureSession.sessionEnvironmentAllowed(false, false));
    }

    @Test
    void signedSessionReportsTheMinecraft263Flavor() throws ReflectiveOperationException {
        Field flavor = SecureSession.class.getDeclaredField("FLAVOR");
        flavor.setAccessible(true);
        assertEquals("plain-mc26.3", flavor.get(null));
    }
}
