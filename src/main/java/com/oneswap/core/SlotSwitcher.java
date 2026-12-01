package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.ClientPlayerInteractionManagerAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.client.network.ClientPlayerEntity;

/**
 * 真正执行换槽的地方。
 *
 * <p>关键点只有一个：换完槽位必须**立刻**把槽位同步给服务端，否则原版会在下一个 tick
 * 才把 SetCarriedItem 包发出去，攻击包可能抢在它前面——那样服务端看到的主手还是旧武器，
 * 秒切不成立。同步走 {@code ClientPlayerInteractionManager#syncSelectedSlot()}，
 * 它同时更新内部 lastSelectedSlot 并发包。</p>
 */
public final class SlotSwitcher {
    private SlotSwitcher() {
    }

    public static boolean switchTo(MinecraftClient mc, ClientPlayerEntity player, int slot) {
        if (mc == null || player == null || mc.interactionManager == null || !PlayerInventory.isValidHotbarIndex(slot)) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        if (inventory.getSelectedSlot() == slot) {
            return false;
        }

        inventory.setSelectedSlot(slot);
        ((ClientPlayerInteractionManagerAccessor) mc.interactionManager).oneswap$syncSelectedSlot();
        interruptUseIfNeeded(player);
        return true;
    }

    private static void interruptUseIfNeeded(ClientPlayerEntity player) {
        if (OneSwapConfig.get().stopUsingItemOnSwap && player.isUsingItem()) {
            player.stopUsingItem();
        }
    }
}
