package com.oneswap.mixin;

import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 暴露 {@link MinecraftClient#doItemUse()}。
 *
 * <p>它是「右键使用物品」的唯一实现：依次对主手、副手试 {@code interactItem}。滑翔烟花要的
 * 正是这条原版顺序，而不是自己发一个 {@code interactItem(OFF_HAND)} 包——后者会绕过主手那轮
 * 判定，遇到可交互方块时行为不一致。</p>
 */
@Mixin(MinecraftClient.class)
public interface MinecraftClientAccessor {
    @Invoker("doItemUse")
    void oneswap$doItemUse();
}
