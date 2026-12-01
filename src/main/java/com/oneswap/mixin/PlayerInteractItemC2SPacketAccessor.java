package com.oneswap.mixin;

import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 放开交互包里的 {@code pitch} 字段。
 *
 * <p>只为了自动投掷风弹的那一个包：包出网之前把俯角换成配置值，服务端就会照着这个角度出手
 * （{@code ServerPlayNetworkHandler#onPlayerInteractItem} 收到包后先
 * {@code player.setAngles(yaw, pitch)} 再做物品使用）。字段是 {@code final}，所以要用
 * {@link Mutable} 把 final 去掉，否则只读访问器没有 setter。</p>
 *
 * <p>yaw 不用动：自动投掷默认就是正下方 90°，水平分量本来就是 0；俯角调小之后方向也该跟玩家
 * 自己的朝向走，用的正是包里原本那个 yaw。</p>
 */
@Mixin(PlayerInteractItemC2SPacket.class)
public interface PlayerInteractItemC2SPacketAccessor {
    @Mutable
    @Accessor("pitch")
    void oneswap$setPitch(float pitch);
}
