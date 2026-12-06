package com.oneswap.mixin;

import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 放开交互包里的 {@code pitch} 字段。
 *
 * <p>只为自动投掷风弹的那一个包：出网前把俯角换成配置值，服务端收到后会先
 * {@code setAngles(yaw, pitch)} 再做物品使用。yaw 不动，方向仍跟玩家自己的朝向。</p>
 */
@Mixin(PlayerInteractItemC2SPacket.class)
public interface PlayerInteractItemC2SPacketAccessor {
    @Mutable
    @Accessor("pitch")
    void oneswap$setPitch(float pitch);
}
