package cn.oleda.find.mixin;

import cn.oleda.find.localflight.LocalFlightManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 飞行中**锁定主手握持物**(用户口径 2026-09-26:「在飞行中需要强制锁定主手握持物
 * (烟花或者三叉戟),屏蔽玩家的 q(丢弃动作)和任何切换主手物品动作」)。
 *
 * <p>为什么挂在 {@code handleKeybinds} 而不是遮罩里:遮罩在场时这些本来就按不动
 * (遮罩吞掉所有按键);真正漏的是**遮罩不在场的那些窗口** —— 空格+E 退出遮罩之后、
 * 每 tick 兜底回补之间那一拍、以及遮罩功能关着的时候。{@code handleKeybinds} 是原版
 * **唯一**在「没有界面、没有覆盖层」时处理这些按键的地方,在这里把点击计数抽干,
 * 就等于无论遮罩在不在都锁住。
 *
 * <p>只吞**输入**,不碰背包:mod 自己换主手走的是 {@code Inventory.setSelectedSlot} /
 * SWAP 背包点击(服务器记账那套),根本不经过输入层,所以不需要任何放行开关 ——
 * 这条红线见 {@code LocalFlightManager} 的类注释「绝不直接改客户端背包」。
 *
 * <p>{@code keyUse}/{@code keyAttack} 故意不动:激流蓄力靠的就是每拍驱动 {@code keyUse}。
 */
@Mixin(Minecraft.class)
public final class O {

    @Inject(method = "handleKeybinds", at = @At("HEAD"))
    private void oleda$lockMainHand(CallbackInfo ci) {
        if (!LocalFlightManager.mainHandLocked()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null) return;
        var o = mc.options;
        drain(o.keyDrop);              // Q:丢弃 —— 飞行中掉一把三叉戟/一组烟花就是丢装备
        drain(o.keySwapOffhand);       // F:与副手对调
        drain(o.keyPickItem);          // 中键:拾取方块并换到主手
        drain(o.keySaveHotbarActivator);
        drain(o.keyLoadHotbarActivator);
        for (KeyMapping slot : o.keyHotbarSlots) drain(slot);   // 1-9:换快捷栏
    }

    /**
     * 把一次按键的点击计数**抽干**。
     *
     * <p>必须 while 抽干而不是抽一次:原版 {@code handleKeybinds} 本身就是 while 循环消费,
     * 残留的计数会在本 tick 或下一 tick 继续触发(等于延迟丢装备)。原版靠
     * {@code Minecraft.setScreen} 里的 {@code KeyMapping.releaseAll()} 达到同样的效果。
     */
    private static void drain(KeyMapping km) {
        while (km != null && km.consumeClick()) {
            // 有意为空:目的就是把 clickCount 减到 0
        }
    }
}
