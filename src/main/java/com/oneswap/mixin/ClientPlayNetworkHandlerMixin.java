package com.oneswap.mixin;

import com.oneswap.core.ThreatTracker;
import com.oneswap.core.TotemRefill;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.entity.EntityStatuses;
import net.minecraft.network.packet.s2c.play.EntityDamageS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public class ClientPlayNetworkHandlerMixin {
    @Inject(method = "onEntityStatus", at = @At("RETURN"))
    private void oneswap$onTotemActivation(EntityStatusS2CPacket packet, CallbackInfo ci) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (packet.getStatus() == EntityStatuses.USE_TOTEM_OF_UNDYING && mc.world != null
                && mc.player != null && packet.getEntity(mc.world) == mc.player) {
            TotemRefill.onActivation();
        }
    }

    // 原版先切到客户端线程，再处理伤害包。RETURN 只观察实际处理的那一次。
    @Inject(method = "onEntityDamage", at = @At("RETURN"))
    private void oneswap$captureEntityDamage(EntityDamageS2CPacket packet, CallbackInfo ci) {
        ThreatTracker.onDamagePacket(MinecraftClient.getInstance(), packet.entityId(), packet.sourceCauseId());
    }
}
