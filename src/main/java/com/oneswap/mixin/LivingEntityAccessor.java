package com.oneswap.mixin;

import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(LivingEntity.class)
public interface LivingEntityAccessor {
    @Accessor("POTION_SWIRLS")
    static TrackedData<List<ParticleEffect>> oneswap$getPotionSwirls() {
        throw new AssertionError();
    }

    @Invoker("calcGlidingVelocity")
    Vec3d oneswap$calcGlidingVelocity(Vec3d velocity);

    @Accessor("ticksSinceLastAttack")
    int oneswap$getTicksSinceLastAttack();

    @Accessor("ticksSinceLastAttack")
    void oneswap$setTicksSinceLastAttack(int ticks);
}
