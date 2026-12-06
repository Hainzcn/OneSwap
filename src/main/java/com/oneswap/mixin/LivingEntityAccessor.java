package com.oneswap.mixin;

import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读写 {@link LivingEntity#ticksSinceLastAttack}。
 *
 * <p>只给长矛突进用：原版 {@code attackWithPiercingWeapon} 会把计时归零，冷却条随后按手上
 * 武器的攻速重算，看起来就像「突进吃掉了斧的冷却」。所以打之前存一份、打完还回去。</p>
 */
@Mixin(LivingEntity.class)
public interface LivingEntityAccessor {
    @Accessor("ticksSinceLastAttack")
    int oneswap$getTicksSinceLastAttack();

    @Accessor("ticksSinceLastAttack")
    void oneswap$setTicksSinceLastAttack(int ticks);
}
