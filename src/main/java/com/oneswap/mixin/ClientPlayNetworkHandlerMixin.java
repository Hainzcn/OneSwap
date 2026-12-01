package com.oneswap.mixin;

import com.oneswap.core.ThreatTracker;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.EntityDamageS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public class ClientPlayNetworkHandlerMixin {
    // 原版先切到客户端线程，再处理伤害包。RETURN 只观察实际处理的那一次。
    @Inject(method = "onEntityDamage", at = @At("RETURN"))
    private void oneswap$captureEntityDamage(EntityDamageS2CPacket packet, CallbackInfo ci) {
        ThreatTracker.onDamagePacket(MinecraftClient.getInstance(), packet.entityId(), packet.sourceCauseId());
    }
}
