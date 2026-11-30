package com.oneswap.mixin;

import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 暴露 {@link MinecraftClient#doItemUse()}。
 *
 * <p>1.21.11 里它是 {@code private}，但从 1.13 起就一直是「右键使用物品」的唯一实现：
 * 依次对主手、副手试一遍 {@code interactItem}，主手那把剑/斧没有使用动作就会自然落到副手。
 * 滑翔烟花要的正是这条<b>原版顺序</b>，而不是自己去发一个 {@code interactItem(OFF_HAND)} 包——
 * 前者与玩家手动右键完全等价，后者会绕过主手那一轮判定，遇到可交互方块时行为不一致。</p>
 */
@Mixin(MinecraftClient.class)
public interface MinecraftClientAccessor {
    @Invoker("doItemUse")
    void oneswap$doItemUse();
}
