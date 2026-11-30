package com.oneswap.mixin;

import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读写原版「快捷栏上方的物品名」那两个私有字段。
 *
 * <p>{@code InGameHud#tick} 每 tick 把 {@code currentStack} 对齐到<b>当前选中的快捷栏格</b>，
 * 一旦发现和 {@code currentStack} 不是同一件（按物品+名字比），就把 {@code heldItemTooltipFade}
 * 重置成「通知时长」并在 {@code renderHeldItemTooltip} 里把名字画在快捷栏上方。想让别的东西
 * 借这套渲染露一次名字，只能在这两个字段上做文章——见 {@code ItemNameOverlay}。</p>
 */
@Mixin(InGameHud.class)
public interface InGameHudAccessor {
    @Accessor("heldItemTooltipFade")
    void oneswap$setHeldItemTooltipFade(int fade);

    @Accessor("currentStack")
    void oneswap$setCurrentStack(ItemStack stack);
}
