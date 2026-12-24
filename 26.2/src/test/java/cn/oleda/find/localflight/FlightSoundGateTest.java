package cn.oleda.find.localflight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlightSoundGateTest {

    @Test
    void suppressesEveryTridentSoundOnlyWhileFlightAudioIsActiveAndEnabled() {
        assertTrue(FlightSoundGate.shouldSuppress(true, true, "minecraft:item.trident.riptide_1"));
        assertTrue(FlightSoundGate.shouldSuppress(true, true, "minecraft:item.trident.throw"));
        assertFalse(FlightSoundGate.shouldSuppress(false, true, "minecraft:item.trident.throw"));
        assertFalse(FlightSoundGate.shouldSuppress(true, false, "minecraft:item.trident.throw"));
    }

    @Test
    void leavesGtaAndEnvironmentSoundsUntouched() {
        assertFalse(FlightSoundGate.shouldSuppress(true, true, "minecraft:block.respawn_anchor.charge"));
        assertFalse(FlightSoundGate.shouldSuppress(true, true, "minecraft:block.portal.trigger"));
        assertFalse(FlightSoundGate.shouldSuppress(true, true, "minecraft:ui.toast.out"));
        assertFalse(FlightSoundGate.shouldSuppress(true, true, "minecraft:item.elytra.flying"));
    }

    @Test
    void recognizesBothLegacyAndNamespacedTridentIdentifiers() {
        assertTrue(FlightSoundGate.isTridentSound("item.trident.thunder"));
        assertTrue(FlightSoundGate.isTridentSound("minecraft:item.trident.return"));
        assertFalse(FlightSoundGate.isTridentSound("minecraft:item.firework_rocket.launch"));
        assertFalse(FlightSoundGate.isTridentSound(null));
    }
}
