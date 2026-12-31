package com.oneswap.mixin;

import net.minecraft.entity.projectile.TridentEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TridentEntity.class)
public interface TridentAccessor {
    @Accessor("dealtDamage")
    boolean oneswap$dealtDamage();
}
