package com.oneswap.mixin;

import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读写原版「快捷栏上方的物品名」那两个私有字段。
 *
 * <p>{@code InGameHud#tick} 每 tick 把 {@code currentStack} 对齐到当前选中格，发现不同就重置
 * {@code heldItemTooltipFade} 并画出名字。想借这套渲染露一次别的物品，只能改这两个字段——
 * 见 {@code ItemNameOverlay}。</p>
 */
@Mixin(InGameHud.class)
public interface InGameHudAccessor {
    @Accessor("heldItemTooltipFade")
    void oneswap$setHeldItemTooltipFade(int fade);

    @Accessor("currentStack")
    void oneswap$setCurrentStack(ItemStack stack);
}
