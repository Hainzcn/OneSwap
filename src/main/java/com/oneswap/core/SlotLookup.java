package com.oneswap.core;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;

/**
 * 玩家背包界面里的槽位判定与定位。
 *
 * <p>只做「这一格是什么、能不能放」的判断，不执行点击；点击由 {@link InventorySwapper} 负责。</p>
 */
final class SlotLookup {
    private SlotLookup() {
    }

    /** 物品栏索引对应的屏幕槽位号，找不到返回 -1。护甲槽与副手槽各占独立索引，不会误认。 */
    static int screenSlot(ScreenHandler handler, PlayerInventory inventory, int inventoryIndex) {
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (slot.inventory == inventory && slot.getIndex() == inventoryIndex) {
                return i;
            }
        }
        return -1;
    }

    /** 玩家自己的物品栏槽位，含快捷栏、主背包与副手。 */
    static boolean isMainSlot(Slot slot, PlayerInventory inventory) {
        return slot.inventory == inventory && slot.getIndex() >= 0
                && slot.getIndex() < PlayerInventory.MAIN_SIZE;
    }

    /** 主背包槽位，不含快捷栏与副手。 */
    static boolean isStorageSlot(Slot slot, PlayerInventory inventory) {
        return isMainSlot(slot, inventory) && !PlayerInventory.isValidHotbarIndex(slot.getIndex());
    }

    /** 这一格能否再并入同一件物品：同类、未满、允许放入。 */
    static boolean canMerge(Slot slot, ItemStack moving) {
        ItemStack stack = slot.getStack();
        return !stack.isEmpty() && ItemStack.areItemsAndComponentsEqual(stack, moving)
                && stack.getCount() < slot.getMaxItemCount(moving) && slot.canInsert(moving);
    }

    /**
     * 往这一格点一下会不会「安放」而不是「互换」。
     *
     * <p>空格直接放入，同类未满才合并；别的物品一律不算——那一下会把格里的东西换到光标上，
     * 等于替玩家重排背包。</p>
     */
    static boolean canReceive(Slot slot, ItemStack moving, PlayerEntity player) {
        return slot.getStack().isEmpty() ? slot.canInsert(moving)
                : slot.canTakeItems(player) && canMerge(slot, moving);
    }

    /** 两格互换对双方是否都合法。 */
    static boolean canExchange(Slot slot, PlayerEntity player, ItemStack before, ItemStack after) {
        return (before.isEmpty() || slot.canTakeItems(player))
                && (after.isEmpty() || (slot.canInsert(after) && after.getCount() <= slot.getMaxItemCount(after)));
    }

    static boolean validSlot(ScreenHandler handler, int slot) {
        return slot >= 0 && slot < handler.slots.size();
    }
}
