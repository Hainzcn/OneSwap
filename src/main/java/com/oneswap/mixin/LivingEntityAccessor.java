package com.oneswap.mixin;

import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LivingEntity.class)
public interface LivingEntityAccessor {
    @Invoker("calcGlidingVelocity")
    Vec3d oneswap$calcGlidingVelocity(Vec3d velocity);

    @Accessor("ticksSinceLastAttack")
    int oneswap$getTicksSinceLastAttack();

    @Accessor("ticksSinceLastAttack")
    void oneswap$setTicksSinceLastAttack(int ticks);
}
