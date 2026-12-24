package cn.oleda.find.mixin;

import cn.oleda.find.localflight.FlightTelemetry;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundSwingPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 发包全流程记录(1.3.16,主人指令「用户操作和发包全流程详细记录」):拦截客户端→服务器的
 * 飞行相关动作包做复盘——自动飞行的踢循环与手动飞行的本人操作共用同一条时间轴。
 *
 * <p>只读记录:绝不 cancel、绝不改动任何包;异常一律吞(与遥测同红线)。覆盖:
 * <ul>
 *   <li>use_item / release_use —— 激流蓄力-释放循环的两端(踢循环的空转与否直读);</li>
 *   <li>swing —— 挥手;fall_flying —— 展鞘翅命令(起飞/兜底重展);</li>
 *   <li>input —— 移动输入包变化(记录内容快照);</li>
 *   <li>move —— 每 tick 移动包,仅 verbose 模式(FindConfig.flightMoveVerbose)。</li>
 * </ul>
 */
@Mixin(Connection.class)
public final class P {
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"))
    private void oleda$logOutgoing(Packet<?> packet, CallbackInfo ci) {
        try {
            if (packet == null || !FlightTelemetry.packetLogEnabled() || !FlightTelemetry.sessionActive()) {
                return;
            }
            if (packet instanceof ServerboundUseItemPacket) {
                FlightTelemetry.pktOut("use_item", null);
            } else if (packet instanceof ServerboundPlayerActionPacket actionPacket) {
                if (actionPacket.getAction() == ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM) {
                    FlightTelemetry.pktOut("release_use", null);
                }
            } else if (packet instanceof ServerboundSwingPacket) {
                FlightTelemetry.pktOut("swing", null);
            } else if (packet instanceof ServerboundPlayerCommandPacket commandPacket) {
                if (commandPacket.getAction() == ServerboundPlayerCommandPacket.Action.START_FALL_FLYING) {
                    FlightTelemetry.pktOut("fall_flying", null);
                }
            } else if (packet instanceof ServerboundPlayerInputPacket) {
                FlightTelemetry.pktOut("input", String.valueOf(packet));
            } else if (FlightTelemetry.moveVerbose() && packet instanceof ServerboundMovePlayerPacket) {
                FlightTelemetry.pktOut("move", String.valueOf(packet));
            }
        } catch (Throwable ignored) {
        }
    }
}
