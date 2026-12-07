package com.oneswap.mixin;

import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 放开交互包里的 {@code yaw} / {@code pitch} 字段。
 *
 * <p>只为需要固定角度的一键投掷：出网前把朝向换成调用方给的角度，服务端收到后会先
 * {@code setAngles(yaw, pitch)} 再做物品使用。</p>
 */
@Mixin(PlayerInteractItemC2SPacket.class)
public interface PlayerInteractItemC2SPacketAccessor {
    @Mutable
    @Accessor("yaw")
    void oneswap$setYaw(float yaw);

    @Mutable
    @Accessor("pitch")
    void oneswap$setPitch(float pitch);
}
