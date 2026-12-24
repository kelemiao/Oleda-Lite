package cn.oleda.find.localflight;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class WalkTargetMathTest {
    @Test
    void unspecifiedYUsesTheReachableSurface() {
        assertEquals(72, WalkTargetMath.referenceY(null, 72));
    }

    @Test
    void specifiedYIsPreservedEvenWhenItDiffersFromTheSurface() {
        assertEquals(12, WalkTargetMath.referenceY(12, 72));
    }
}
