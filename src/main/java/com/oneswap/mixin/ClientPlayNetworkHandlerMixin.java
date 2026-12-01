package com.oneswap.mixin;

import com.oneswap.core.ThreatTracker;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.EntityDamageS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 伤害包旁路。
 *
 * <p>{@code ServerWorld#sendEntityDamage} 用 {@code sendToNearbyPlayers} 广播这个包，
 * 所以附近每个客户端都能知道「谁打了谁」——包括中立生物被谁激怒。这是客户端唯一能拿到
 * 攻击者归属的通道：{@code LivingEntity#lastDamageSource} 是 private 且无 getter，
 * {@code getAttacker()} 在客户端恒为空。</p>
 *
 * <p>注入在 HEAD 而不是 TAIL：TAIL 时如果包是被 {@code forceMainThread} 重新排队的，
 * 代码仍可能跑在网络线程上。HEAD 只读两个 int，不碰世界，任何线程都安全，
 * 真正的解析交给 {@link ThreatTracker#onClientTick}。</p>
 */
@Mixin(ClientPlayNetworkHandler.class)
public class ClientPlayNetworkHandlerMixin {
    @Inject(method = "onEntityDamage", at = @At("HEAD"))
    private void oneswap$captureEntityDamage(EntityDamageS2CPacket packet, CallbackInfo ci) {
        ThreatTracker.onDamagePacket(packet.entityId(), packet.sourceCauseId());
    }
}
