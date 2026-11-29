package com.oneswap.mixin;

import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读写 {@link LivingEntity#ticksSinceLastAttack}。
 *
 * <p>只给长矛秒切用：突进是长矛的动作，不该占用手上那把剑/斧的蓄力。原版
 * {@code attackWithPiercingWeapon} 内部会调 {@code beforePlayerAttack()}，把
 * {@code ticksSinceLastAttack} 归零——冷却条随后按手上武器的攻速重算，看起来就像
 * 「突进吃掉了斧的冷却」。所以打之前存一份、打完还回去。</p>
 *
 * <p>字段是 {@code protected}，没法从外部直接改，只能开个 accessor。这里只动客户端玩家的
 * 这一份：服务端那份由 STAB 自己归零，但没有别的地方读它来卡突进。</p>
 */
@Mixin(LivingEntity.class)
public interface LivingEntityAccessor {
    @Accessor("ticksSinceLastAttack")
    int oneswap$getTicksSinceLastAttack();

    @Accessor("ticksSinceLastAttack")
    void oneswap$setTicksSinceLastAttack(int ticks);
}
