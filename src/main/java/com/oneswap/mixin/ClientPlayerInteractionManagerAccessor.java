package com.oneswap.mixin;

import net.minecraft.client.network.ClientPlayerInteractionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ClientPlayerInteractionManager.class)
public interface ClientPlayerInteractionManagerAccessor {
    /**
     * 原版私有方法，作用是把当前槽位立刻同步给服务端（更新 lastSelectedSlot 并发 SetCarriedItem 包）。
     * 秒切必须用它，不能等到下一个 tick 的自然同步。
     */
    @Invoker("syncSelectedSlot")
    void oneswap$syncSelectedSlot();
}
