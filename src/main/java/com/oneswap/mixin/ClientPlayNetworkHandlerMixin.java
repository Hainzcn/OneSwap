package com.oneswap.mixin;

import com.oneswap.core.AttackSignals;
import com.oneswap.core.TotemRefill;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.entity.EntityStatuses;
import net.minecraft.network.packet.s2c.play.EntityAnimationS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityDamageS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket;
import net.minecraft.network.packet.s2c.play.ExplosionS2CPacket;
import net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public class ClientPlayNetworkHandlerMixin {
    @Inject(method = "onEntityStatus", at = @At("RETURN"))
    private void oneswap$onEntityStatus(EntityStatusS2CPacket packet, CallbackInfo ci) {
        var mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) return;
        var entity = packet.getEntity(mc.world);
        if (packet.getStatus() == EntityStatuses.USE_TOTEM_OF_UNDYING && entity == mc.player) {
            TotemRefill.onActivation();
        }
        AttackSignals.status(mc, entity, packet.getStatus());
    }

    @Inject(method = "onEntityAnimation", at = @At("RETURN"))
    private void oneswap$onSwing(EntityAnimationS2CPacket packet, CallbackInfo ci) {
        var mc = MinecraftClient.getInstance();
        if (mc.world != null && packet.getAnimationId() == EntityAnimationS2CPacket.SWING_MAIN_HAND) {
            AttackSignals.melee(mc, mc.world.getEntityById(packet.getEntityId()), false);
        }
    }

    @Inject(method = "onExplosion", at = @At("RETURN"))
    private void oneswap$onExplosion(ExplosionS2CPacket packet, CallbackInfo ci) {
        AttackSignals.explosion(MinecraftClient.getInstance(), packet);
    }

    @Inject(method = "onPlaySound", at = @At("RETURN"))
    private void oneswap$onCombatSound(PlaySoundS2CPacket packet, CallbackInfo ci) {
        AttackSignals.sound(MinecraftClient.getInstance(), packet);
    }

    // 原版先切到客户端线程，再处理伤害包。RETURN 只观察实际处理的那一次。
    @Inject(method = "onEntityDamage", at = @At("RETURN"))
    private void oneswap$captureEntityDamage(EntityDamageS2CPacket packet, CallbackInfo ci) {
        AttackSignals.damage(MinecraftClient.getInstance(), packet);
    }
}
