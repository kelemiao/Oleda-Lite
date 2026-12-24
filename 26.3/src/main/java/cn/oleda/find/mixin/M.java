package cn.oleda.find.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import cn.oleda.find.FastArrivalClient;

/**
 * VoxelMap 传送接管(2026-09-19,与 Xaero 的 E/F/I 同模式)。
 *
 * <p>{@code VoxelConstants.playerRunTeleportCommand(x, y, z)} 是 VoxelMap 所有传送入口
 * (GuiWaypoints 的传送按钮、GuiPersistentMap 右键传送)的唯一咽喉:它按配置模板
 * ("tp %p %x %y %z")拼出命令后走原版 {@code player.connection.sendCommand}。
 * 在 HEAD 拦截,native 命令根本不会拼、不会发。
 *
 * <p>不装 VoxelMap 时本 mixin 静默跳过(与 Xaero 三条一样,实测仅告警不崩);
 * {@code require = 0} 让未来 VoxelMap 改方法名时最多降级为"不接管",不会炸启动。
 * 开关:FindConfig.voxelmapTeleportIntercept(默认开,"自由适配和切换")。
 */
@Mixin(targets = "com.mamiyaotaru.voxelmap.VoxelConstants")
public final class M {
    @Inject(method = "playerRunTeleportCommand", at = @At("HEAD"), cancellable = true, require = 0)
    private static void oleda$interceptVoxelMapTeleport(double x, double y, double z, CallbackInfo ci) {
        // 调试串保持 ASCII：mixin 整包跳过字符串加密，中文会被发版闸(明文中文不变式)拦下。
        if (cn.oleda.find.localflight.FlightController.DEBUG) {
            System.out.println("[Oleda][voxelmap] teleport-intercept x=" + x + " y=" + y + " z=" + z);
        }
        if (FastArrivalClient.interceptVoxelMapTeleport(x, z)) {
            ci.cancel();
        }
    }
}
