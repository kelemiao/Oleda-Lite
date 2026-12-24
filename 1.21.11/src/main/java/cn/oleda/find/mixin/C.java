package cn.oleda.find.mixin;

import cn.oleda.find.FastArrivalClient;
import cn.oleda.find.localflight.FlightTelemetry;
import cn.oleda.find.localflight.TakeoffChunkPin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public final class C {
    @Unique private Vec3 oleda$beforePosition;
    @Unique private Vec3 oleda$beforeVelocity;

    @Inject(method = "handleSetTime", at = @At("RETURN"))
    private void oleda$clockSample(ClientboundSetTimePacket packet, CallbackInfo ci) {
        try {
            if (FlightTelemetry.probePackets()) {
                FlightTelemetry.serverClock(packet.gameTime(), Minecraft.getInstance().player);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "handleMovePlayer", at = @At("HEAD"))
    private void oleda$beforeMovePlayer(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (!mc.isSameThread() || !FlightTelemetry.probePackets() || mc.player == null) return;
            oleda$beforePosition = mc.player.position();
            oleda$beforeVelocity = mc.player.getDeltaMovement();
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "sendCommand", at = @At("HEAD"), cancellable = true)
    private void oleda$interceptCommand(String command, CallbackInfo ci) {
        if (FastArrivalClient.interceptCommand(command)) ci.cancel();
    }

    /**
     * 小镇传送落点抓取(2026-09-24):位置包（服务端强设位置）应用完成后取一次。
     * 这里是「传送后那一瞬间的精确坐标」——比每 tick 的跳变检测早、且就是服务端下发值。
     */
    @Inject(method = "handleMovePlayer", at = @At("RETURN"))
    private void oleda$afterMovePlayer(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        cn.oleda.find.town.TownCommandWatcher.onPositionApplied();
        // 1.3.16 全流程记录:拽人校正包(服务端强设位置)留档——与 pos_jump 互为印证。
        try {
            Vec3 pos = packet.change().position();
            FlightTelemetry.positionIn(String.format(java.util.Locale.ROOT, "x=%.1f,y=%.1f,z=%.1f", pos.x, pos.y, pos.z),
                    packet.id(), Minecraft.getInstance().player, oleda$beforePosition, oleda$beforeVelocity);
        } catch (Throwable ignored) {
        } finally {
            oleda$beforePosition = null;
            oleda$beforeVelocity = null;
        }
        cn.oleda.find.localflight.LocalFlightManager.noteServerPositionCorrection(
                System.currentTimeMillis());
    }

    /**
     * 服务器冲量包(1.3.16):激流结算/击退的原始证据——到达时刻 + 速度矢量直读,
     * 不必再从耐久Δ/spin 旗反推「这一脚服务端认没认」(09-13 §8 仪器化欠账)。
     */
    @Inject(method = "handleSetEntityMotion", at = @At("HEAD"))
    private void oleda$onSetEntityMotion(
            net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket packet, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || packet == null) return;
            if (packet.getId() != mc.player.getId()) return;
            Vec3 v = packet.getMovement();
            double spdMps = Math.hypot(v.x, v.z) * 20.0;
            try {
                FlightTelemetry.motionIn(String.format(java.util.Locale.ROOT, "vx=%.1f,vy=%.1f,vz=%.1f,spd=%.1f",
                        v.x, v.y, v.z, spdMps), packet, v, mc.isSameThread(), mc.player);
            } catch (Throwable ignored) {
            }
            // 1.3.17 P2 自适应落沿:latch 真结算时刻(spd≥30 才生效,清零包不算)。
            long now = System.currentTimeMillis();
            cn.oleda.find.localflight.LocalFlightManager.noteServerMotion(now, spdMps);
            cn.oleda.find.localflight.FlightController.noteDiagnosticServerMotion(now);
            cn.oleda.find.localflight.LocalFlightManager.noteTakeoffMotionVy(v.y);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 起飞点区块保留:本地飞行运镜期间挡下针对起飞点附近区块的 ForgetLevelChunk,
     * 让锁定巡航时脚下的地形多撑一段(详见 TakeoffChunkPin 的能力边界注释)。
     */
    @Inject(method = "handleForgetLevelChunk", at = @At("HEAD"), cancellable = true)
    private void oleda$keepTakeoffChunks(ClientboundForgetLevelChunkPacket packet, CallbackInfo ci) {
        if (packet == null || packet.pos() == null) return;
        Minecraft mc = Minecraft.getInstance();
        String dim = mc != null && mc.level != null ? mc.level.dimension().identifier().toString() : null;
        if (TakeoffChunkPin.shouldKeep(packet.pos().x, packet.pos().z, dim)) {
            ci.cancel();
        }
    }
}
