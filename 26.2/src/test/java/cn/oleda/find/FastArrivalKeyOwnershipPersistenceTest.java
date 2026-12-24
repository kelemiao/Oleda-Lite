package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FastArrivalKeyOwnershipPersistenceTest {
    @TempDir Path dir;

    @Test
    void encryptedKeyOwnershipRoundTripsWithSettings() {
        FindConfig before = new FindConfig(dir);
        before.fastArrivalKid = "kid";
        before.fastArrivalKeyEnc = "v2:ciphertext";
        before.fastArrivalKeyOwnerUuid = "uuid-owner";
        before.fastArrivalKeyOwnerName = "Alice";
        before.save();

        FindConfig after = new FindConfig(dir);
        after.load();
        assertEquals("uuid-owner", after.fastArrivalKeyOwnerUuid);
        assertEquals("Alice", after.fastArrivalKeyOwnerName);
    }
}
