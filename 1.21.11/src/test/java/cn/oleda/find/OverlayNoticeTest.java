package cn.oleda.find;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lite replaces every notification card with the vanilla action bar above the hot bar
 * ({@code player.displayClientMessage(text, true)}, what Tweakeroo's "已切换 伪潜行为 关闭" uses).
 */
class OverlayNoticeTest {
    private static final Unsafe UNSAFE = unsafe();
    private static Field instance;
    private Object previousInstance;
    private Minecraft client;
    private RecordingPlayer player;

    @BeforeAll static void bootstrap() {
        // A player is an Entity; its static initialiser registers vanilla content and needs the bootstrap.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach void connect() throws Exception {
        instance = Minecraft.class.getDeclaredField("instance");
        instance.setAccessible(true);
        previousInstance = instance.get(null);
        player = allocate(RecordingPlayer.class);
        player.shown = new ArrayList<>();
        client = allocate(Minecraft.class);
        client.player = player;
        client.level = allocate(ClientLevel.class);
        instance.set(null, client);
    }

    @AfterEach void restore() throws Exception {
        instance.set(null, previousInstance);
    }

    @Test void textGoesToTheActionBarAsOneLiteralMessage() {
        OverlayNotice.actionBar("§f已切换 激流烟花 为 §a开启");
        OverlayNotice.actionBar(client, "second line");

        assertEquals(List.of("§f已切换 激流烟花 为 §a开启|overlay", "second line|overlay"), player.shown,
                "one vanilla message per call, always on the action bar");
    }

    @Test void warningIsAPrefixedActionBarLineWithItsDetailAppended() {
        OverlayNotice.warning("激流烟花暂不可用", "进入世界后才能启用激流烟花");
        OverlayNotice.text("服务器注册成功", "结构索引与中转已解锁");
        OverlayNotice.text("只有标题", "");

        assertEquals(List.of(
                "§e[欧乐达] 激流烟花暂不可用 · 进入世界后才能启用激流烟花|overlay",
                "服务器注册成功 · 结构索引与中转已解锁|overlay",
                "只有标题|overlay"), player.shown);
    }

    @Test void nobodyToListenToMeansNothingIsSaidAndNothingBreaks() throws Exception {
        instance.set(null, null);
        OverlayNotice.actionBar("no game");
        OverlayNotice.actionBar(null, "no game");

        instance.set(null, client);
        client.player = null;
        OverlayNotice.actionBar("no player");
        OverlayNotice.warning("title", "detail");

        client.player = player;
        OverlayNotice.actionBar("");
        OverlayNotice.actionBar("   ");
        OverlayNotice.actionBar(null);

        assertTrue(player.shown.isEmpty(), "no player, blank text or null must not reach the player");
    }

    private static <T> T allocate(Class<T> type) throws InstantiationException {
        return type.cast(UNSAFE.allocateInstance(type));
    }

    private static Unsafe unsafe() {
        try {
            Field singleton = Unsafe.class.getDeclaredField("theUnsafe");
            singleton.setAccessible(true);
            return (Unsafe) singleton.get(null);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    /** Only the final vanilla display is replaced. */
    private static final class RecordingPlayer extends LocalPlayer {
        List<String> shown;
        private RecordingPlayer() { super(null, null, null, null, null, null, false); }
        @Override public void displayClientMessage(Component text, boolean actionBar) {
            shown.add(text.getString() + "|" + (actionBar ? "overlay" : "chat"));
        }
    }
}
