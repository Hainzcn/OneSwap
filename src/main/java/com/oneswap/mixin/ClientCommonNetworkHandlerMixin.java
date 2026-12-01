package com.oneswap.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.oneswap.core.WindChargeThrow;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientCommonNetworkHandler;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(ClientCommonNetworkHandler.class)
public class ClientCommonNetworkHandlerMixin {
    @Shadow
    @Final
    protected MinecraftClient client;

    @WrapMethod(method = "sendPacket")
    private void oneswap$aimWindCharge(Packet<?> packet, Operation<Void> original) {
        ClientPlayerEntity player = client.player;
        if (player == null || !(packet instanceof PlayerInteractItemC2SPacket interact)) {
            original.call(packet);
            return;
        }
        Float pitch = WindChargeThrow.consumeAimPitch(interact.getHand());
        if (pitch == null || pitch == interact.getPitch()) {
            original.call(packet);
            return;
        }

        // 原版使用物品时会更新服务端朝向。交互结束后立即恢复，静止视角也能正确突进。
        var restoreLook = new PlayerMoveC2SPacket.LookAndOnGround(interact.getYaw(), interact.getPitch(),
                player.isOnGround(), player.horizontalCollision);
        ((PlayerInteractItemC2SPacketAccessor) (Object) interact).oneswap$setPitch(pitch);
        original.call(interact);
        original.call(restoreLook);
    }
}
