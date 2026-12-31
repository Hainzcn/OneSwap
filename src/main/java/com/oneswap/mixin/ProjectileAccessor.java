package com.oneswap.mixin;

import net.minecraft.entity.projectile.ProjectileEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ProjectileEntity.class)
public interface ProjectileAccessor {
    @Accessor("leftOwner")
    boolean oneswap$leftOwner();
}
