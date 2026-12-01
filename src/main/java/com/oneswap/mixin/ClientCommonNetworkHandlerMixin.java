package com.oneswap.mixin;

import com.oneswap.core.WindChargeThrow;
import net.minecraft.client.network.ClientCommonNetworkHandler;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 自动投掷风弹的落点就在这一个方法里：交互包出网之前，把它的俯角换成我们想要的值。
 *
 * <p>为什么不改玩家自己的 {@code pitch}：{@code Entity#setAngles} 会把 {@code prevPitch} 一起
 * 掀翻，摄像机插值当场抖一帧；而且改的是真实朝向，移动包、别的模组、射线检测都会跟着看到这份
 * 假角度。改包则一点副作用都没有——玩家的镜头、{@code ClientPlayerEntity} 的朝向字段、
 * 这一 tick 的 {@code PlayerMoveC2SPacket} 全部原样。</p>
 *
 * <p>服务端那一侧是原版自己的逻辑：{@code ServerPlayNetworkHandler#onPlayerInteractItem} 先按
 * 包里的 yaw / pitch {@code player.setAngles(...)}，再调
 * {@code interactionManager.interactItem(...)}；{@code WindChargeItem#use} 于是拿着这个角度
 * 生成风弹。也就是说这跟玩家真的低头扔了一发<b>完全等价</b>，物品也照常从背包里扣——
 * 没有凭空生成任何东西。</p>
 *
 * <p>注入在 {@code ClientCommonNetworkHandler#sendPacket}（{@code ClientPlayNetworkHandler} 没
 * 重写它），且只碰 {@link PlayerInteractItemC2SPacket}：这个方法每秒会被调很多次，所以第一件事
 * 是类型判断，之后才去问 {@link WindChargeThrow#consumeAimPitch}——它在没有待改写角度时立刻
 * 返回 null，等于一次普通的 if。</p>
 */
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
