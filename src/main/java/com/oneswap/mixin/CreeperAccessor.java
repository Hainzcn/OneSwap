package com.oneswap.mixin;

import net.minecraft.entity.mob.CreeperEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(CreeperEntity.class)
public interface CreeperAccessor {
    @Accessor("currentFuseTime")
    int oneswap$currentFuseTime();

    @Accessor("fuseTime")
    int oneswap$fuseTime();

    @Accessor("explosionRadius")
    int oneswap$explosionRadius();
}
