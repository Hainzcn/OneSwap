package com.oneswap.mixin;

import com.oneswap.core.WindChargeThrow;
import net.minecraft.client.network.ClientCommonNetworkHandler;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 仅在风弹交互包发送前改写俯角，不修改客户端视角。 */
@Mixin(ClientCommonNetworkHandler.class)
public class ClientCommonNetworkHandlerMixin {
    @Inject(method = "sendPacket", at = @At("HEAD"))
    private void oneswap$aimWindCharge(Packet<?> packet, CallbackInfo ci) {
        if (!(packet instanceof PlayerInteractItemC2SPacket interact)) {
            return;
        }
        Float pitch = WindChargeThrow.consumeAimPitch(interact.getHand());
        if (pitch == null) {
            return;
        }
        ((PlayerInteractItemC2SPacketAccessor) (Object) interact).oneswap$setPitch(pitch);
    }
}
