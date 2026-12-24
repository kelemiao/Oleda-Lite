package cn.oleda.find.cinematic;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class FlightCameraRendererInvalidationTest {

    @Test
    void invalidatesOcclusionAndRebuildsCloudsTogether() {
        int[] calls = new int[2];

        FlightCameraDirector.invalidateGraphAndClouds(() -> calls[0]++, () -> calls[1]++);

        assertEquals(1, calls[0], "the section occlusion graph must be invalidated");
        assertEquals(1, calls[1], "the cloud renderer must be marked for rebuild");
    }
}
