package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.ClientPlayerInteractionManagerAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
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
        if (mc == null || player == null || slot < 0 || slot > WeaponScanner.HOTBAR_SIZE - 1) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        if (inventory.getSelectedSlot() == slot) {
            return false;
        }

        inventory.setSelectedSlot(slot);
        syncSelectedSlot(mc, slot);
        // 选中格变了，上一 tick 缓存的「该切哪把锤」可能已经不成立
        WeaponScanner.invalidateMaceCache();
        interruptUseIfNeeded(player);
        return true;
    }

    /**
     * 换走手上的物品前，先中断正在使用它（拉弓、举盾、进食），避免动作卡在已经不在手里的物品上。
     *
     * <p>背包路径（{@link InventorySwapper}）不经过 {@link #switchTo}，但同样会把物品从手上拿走，
     * 所以那两条路也调这个方法，行为与快捷栏路径保持一致。</p>
     */
    public static void interruptUseIfNeeded(ClientPlayerEntity player) {
        if (player == null || !OneSwapConfig.get().stopUsingItemOnSwap || !player.isUsingItem()) {
            return;
        }
        try {
            player.stopUsingItem();
        } catch (Throwable ignored) {
            // 中断使用失败不影响换槽本身
        }
    }

    private static void syncSelectedSlot(MinecraftClient mc, int slot) {
        if (mc.interactionManager != null) {
            try {
                ((ClientPlayerInteractionManagerAccessor) mc.interactionManager).oneswap$syncSelectedSlot();
                return;
            } catch (Throwable ignored) {
                // 落到下面直接发包兜底
            }
        }
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(slot));
        }
    }
}
