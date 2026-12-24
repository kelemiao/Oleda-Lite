package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FastArrivalTpParserTest {
    @Test
    void parsesAbsoluteCoordinateTpAndDropsY() {
        var target = FastArrivalTpParser.parse("tp 10.5 64 -20");

        assertTrue(target.isPresent());
        assertEquals(10.5, target.get().x());
        assertEquals(-20.0, target.get().z());
    }

    @Test
    void acceptsSelfNamedTeleportForms() {
        // VoxelMap 默认模板 "tp %p %x %y %z":%p 是本地玩家名
        var named = FastArrivalTpParser.parseLocal("tp KeleMiao 100 64 -200", 0, 0, 0, "kelemiao");
        assertTrue(named.isPresent());
        assertEquals(100.0, named.get().x(), 1e-9);
        assertEquals(-200.0, named.get().z(), 1e-9);

        // @p(最近玩家=自己)也应认
        var nearest = FastArrivalTpParser.parseLocal("tp @p 100 64 200", 0, 0, 0, null);
        assertTrue(nearest.isPresent());

        // 别人的名字不认(不劫持玩家→玩家的传送)
        var other = FastArrivalTpParser.parseLocal("tp SomeoneElse 100 64 200", 0, 0, 0, "kelemiao");
        assertTrue(other.isEmpty());

        // 带 ~ 相对坐标的自传送:y 的基准是传入的 originY(玩家当前高度),不再是写死的 0
        var relative = FastArrivalTpParser.parseLocal("tp kelemiao ~10 ~ ~-5", 100, 80, 200, "kelemiao");
        assertTrue(relative.isPresent());
        assertEquals(110.0, relative.get().x(), 1e-9);
        assertEquals(80.0, relative.get().y(), 1e-9, "~ 必须解析成玩家当前 y");
        assertEquals(195.0, relative.get().z(), 1e-9);

        // "~5" = 当前 +5;"~-5" = 当前 -5
        var offset = FastArrivalTpParser.parseLocal("tp @s 100 ~5 200", 0, 80, 0, null);
        assertTrue(offset.isPresent());
        assertEquals(85.0, offset.get().y(), 1e-9);
    }

    @Test
    void acceptsSignedIntegersAndWhitespace() {
        assertTrue(FastArrivalTpParser.parse("  tp   -10 100 +20  ").isPresent());
    }

    @Test
    void rejectsNonCoordinateOrExtraArguments() {
        assertFalse(FastArrivalTpParser.parse("tp player").isPresent());
        assertTrue(FastArrivalTpParser.parse("tp @s 1 2 3").isPresent());
        assertFalse(FastArrivalTpParser.parse("tp ~1 64 3").isPresent());
        assertFalse(FastArrivalTpParser.parse("tp 1 2 3 4").isPresent());
        assertFalse(FastArrivalTpParser.parse("say tp 1 2 3").isPresent());
    }

    @Test
    void rejectsNonFiniteNumbers() {
        assertFalse(FastArrivalTpParser.parse("tp NaN 64 1").isPresent());
        assertFalse(FastArrivalTpParser.parse("tp Infinity 64 1").isPresent());
    }

    @Test
    void resolvesXaeroRelativeCoordinatesAgainstPlayerOrigin() {
        var target = FastArrivalTpParser.parse("tp @s ~-10 70 ~5", 100, -20);
        assertTrue(target.isPresent());
        assertEquals(90.0, target.get().x());
        assertEquals(-15.0, target.get().z());
    }

    @Test
    void acceptsLeadingSlashFromXaeroCommandDispatch() {
        assertTrue(FastArrivalTpParser.parse("/tp 10 64 20").isPresent());
        assertTrue(FastArrivalTpParser.parse("/tp @s ~-10 70 ~5", 100, -20).isPresent());
    }

    @Test
    void parsesXaeroDimensionExecuteWrapper() {
        var target = FastArrivalTpParser.parse("execute as @s in minecraft:overworld run tp 120 70 -45");
        assertTrue(target.isPresent());
        assertEquals(120.0, target.get().x());
        assertEquals(-45.0, target.get().z());
    }

    @Test
    void acceptsTeleportAliasAndRelativeCoordinatesInsideExecuteWrapper() {
        var target = FastArrivalTpParser.parse("/execute as @s run teleport @s ~-10 70 ~5", 100, -20);
        assertTrue(target.isPresent());
        assertEquals(90.0, target.get().x());
        assertEquals(-15.0, target.get().z());
    }

    @Test
    void extractsPlayerNameFromXaeroPlayerTeleportCommand() {
        assertEquals("Alex", FastArrivalTpParser.parsePlayer("/tp @s Alex").orElseThrow());
    }
}
