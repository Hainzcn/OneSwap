package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 执行需要服务端确认的背包槽位交换。 */
public final class InventorySwapper {
    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");

    private InventorySwapper() {
    }

    /** 将光标物品放回主背包；空间不足时保留在光标上。 */
    public static boolean returnCursorToInventory(MinecraftClient mc, ClientPlayerEntity player,
                                                  ScreenHandler handler) {
        if (handler == null) {
            return false;
        }
        ItemStack cursor = handler.getCursorStack();
        if (cursor.isEmpty()) {
            return true;
        }
        if (mc == null || player == null || mc.interactionManager == null) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        int target = findEmptyStorageSlot(handler, inventory, cursor);
        if (target < 0) {
            LOGGER.warn("[OneSwap] Cursor still holds {} x{}, no free main-inventory slot to put it back; leaving it on the cursor",
                    cursor.getItem(), cursor.getCount());
            return false;
        }
        LOGGER.info("[OneSwap] Cursor holds {} x{}, returning it to main-inventory slot {}",
                cursor.getItem(), cursor.getCount(), target);

        if (player.isInCreativeMode()) {
            // 创造模式：光标上那摞往往只是客户端克隆（服务端光标是空的），点击会被理解成
            // 「从空格取东西」，物品就在这一来一回里没了。改成直接设槽位，服务端照单全收
            ItemStack moving = cursor.copy();
            if (!setSlotCreative(mc, player, handler, target, moving)) {
                return false;
            }
            handler.setCursorStack(ItemStack.EMPTY);
            return true;
        }

        mc.interactionManager.clickSlot(handler.syncId, target, 0, SlotActionType.PICKUP, player);
        // 点击之后光标上是一个新实例，必须重新取一次；继续用原来那个引用会「永远非空」，
        // 于是又对着一个空格补一发空点击，白白多一个包
        ItemStack remaining = handler.getCursorStack();
        if (!remaining.isEmpty()) {
            // 只合并进去一部分，剩下的还得找空格（同样只找主背包）
            int rest = findEmptyStorageSlot(handler, inventory, remaining);
            if (rest >= 0) {
                mc.interactionManager.clickSlot(handler.syncId, rest, 0, SlotActionType.PICKUP, player);
            }
        }
        if (!handler.getCursorStack().isEmpty()) {
            LOGGER.warn("[OneSwap] {} x{} left on the cursor (inventory full), handing it over to vanilla",
                    handler.getCursorStack().getItem(), handler.getCursorStack().getCount());
            return false;
        }
        return true;
    }

    /** 创造模式下通过权威设槽包更新玩家背包槽位。 */
    public static boolean setSlotCreative(MinecraftClient mc, ClientPlayerEntity player,
                                          ScreenHandler handler, int screenSlot, ItemStack stack) {
        if (mc == null || mc.interactionManager == null || player == null || handler == null) {
            return false;
        }
        if (!player.isInCreativeMode()) {
            return false;
        }
        // 服务端那份 slot 编号永远是玩家背包界面的编号：开着箱子/工作台时两套编号对不上，
        // 这时候硬设会把物品写到别的格里去，宁可不做
        if (handler != player.playerScreenHandler) {
            return false;
        }
        // 服务端只接受 1..45 这批「玩家自己的槽位」
        if (screenSlot < 1 || screenSlot > 45) {
            return false;
        }
        // 本地先对齐，避免等服务端同步那一两 tick 里读到旧值
        handler.getSlot(screenSlot).setStack(stack.copy());
        mc.interactionManager.clickCreativeStack(stack.copy(), screenSlot);
        return true;
    }

    /** 交换玩家界面的两个槽位，并检查本地交换结果。 */
    public static boolean swapSlots(MinecraftClient mc, ClientPlayerEntity player,
                                    PlayerScreenHandler handler, int slotA, int slotB) {
        if (mc.interactionManager == null || player.currentScreenHandler != handler
                || !handler.getCursorStack().isEmpty() || slotA == slotB
                || !validSlot(handler, slotA) || !validSlot(handler, slotB)) {
            return false;
        }
        Slot first = handler.getSlot(slotA);
        Slot second = handler.getSlot(slotB);
        ItemStack a = first.getStack().copy();
        ItemStack b = second.getStack().copy();
        if (!canExchange(first, player, a, b) || !canExchange(second, player, b, a)) {
            return false;
        }
        if (ItemStack.areEqual(a, b)) {
            return true;
        }
        if (player.isInCreativeMode()) {
            if (!setSlotCreative(mc, player, handler, slotA, b)
                    || !setSlotCreative(mc, player, handler, slotB, a)) {
                return false;
            }
        } else {
            pickUp(mc, player, handler, slotA);
            if (!first.getStack().isEmpty() || !ItemStack.areEqual(handler.getCursorStack(), a)) {
                return false;
            }
            pickUp(mc, player, handler, slotB);
            if (!ItemStack.areEqual(second.getStack(), a) || !ItemStack.areEqual(handler.getCursorStack(), b)) {
                if (first.getStack().isEmpty() && ItemStack.areEqual(second.getStack(), b)
                        && ItemStack.areEqual(handler.getCursorStack(), a)) {
                    pickUp(mc, player, handler, slotA);
                }
                return false;
            }
            if (!b.isEmpty()) {
                pickUp(mc, player, handler, slotA);
            }
        }
        if (!ItemStack.areEqual(first.getStack(), b) || !ItemStack.areEqual(second.getStack(), a)
                || !handler.getCursorStack().isEmpty()) {
            LOGGER.warn("[OneSwap] Slot swap did not complete locally");
            return false;
        }
        if (!player.isInCreativeMode()) {
            keepEmptyHand(player, first, b);
            keepEmptyHand(player, second, a);
        }
        return true;
    }

    private static void pickUp(MinecraftClient mc, ClientPlayerEntity player, ScreenHandler handler, int slot) {
        mc.interactionManager.clickSlot(handler.syncId, slot, 0, SlotActionType.PICKUP, player);
    }

    private static void keepEmptyHand(ClientPlayerEntity player, Slot slot, ItemStack after) {
        PlayerInventory inventory = player.getInventory();
        if (slot.inventory == inventory && after.isEmpty()) {
            keepEmptyHand(inventory, slot.getIndex());
        }
    }

    private static void keepEmptyHand(PlayerInventory inventory, int index) {
        if (index == PlayerInventory.OFF_HAND_SLOT) {
            IpnCompat.keepOffhand();
        } else if (index == inventory.getSelectedSlot()) {
            IpnCompat.keepMainHand(index);
        }
    }

    private static boolean canExchange(Slot slot, ClientPlayerEntity player, ItemStack before, ItemStack after) {
        return (before.isEmpty() || slot.canTakeItems(player))
                && (after.isEmpty() || (slot.canInsert(after) && after.getCount() <= slot.getMaxItemCount(after)));
    }

    private static boolean validSlot(ScreenHandler handler, int slot) {
        return slot >= 0 && slot < handler.slots.size();
    }

    /**
     * 主背包里第一个空的、放得下这摞东西的格子（屏幕槽位号）。
     *
     * <p>只认主背包（索引 9..35），跳过快捷栏与副手——见
     * {@link #returnCursorToInventory} 里对快捷栏的说明。</p>
     */
    private static int findEmptyStorageSlot(ScreenHandler handler, PlayerInventory inventory, ItemStack moving) {
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (!isStorageSlot(slot, inventory)) {
                continue;
            }
            if (slot.getStack().isEmpty() && slot.canInsert(moving)) {
                return i;
            }
        }
        return -1;
    }

    static boolean canMergeInto(Slot slot, ItemStack moving) {
        ItemStack stack = slot.getStack();
        return !stack.isEmpty() && ItemStack.areItemsAndComponentsEqual(stack, moving)
                && stack.getCount() < slot.getMaxItemCount(moving) && slot.canInsert(moving);
    }

    static boolean isPlayerMainSlot(Slot slot, PlayerInventory inventory) {
        return slot.inventory == inventory && slot.getIndex() >= 0
                && slot.getIndex() < PlayerInventory.MAIN_SIZE;
    }

    /** 主背包（不含快捷栏）的那一格。 */
    private static boolean isStorageSlot(Slot slot, PlayerInventory inventory) {
        return isPlayerMainSlot(slot, inventory) && !PlayerInventory.isValidHotbarIndex(slot.getIndex());
    }

    /** 将主背包槽与指定快捷栏槽交换，并标记可能被 IPN 补充的空手槽。 */
    public static boolean swapWithHotbar(MinecraftClient mc, ClientPlayerEntity player,
                                         int inventoryIndex, int hotbarSlot) {
        if (mc == null || player == null || mc.interactionManager == null) {
            return false;
        }
        if (inventoryIndex < PlayerInventory.HOTBAR_SIZE || inventoryIndex >= PlayerInventory.MAIN_SIZE) {
            return false;
        }
        if (!PlayerInventory.isValidHotbarIndex(hotbarSlot)) {
            return false;
        }

        PlayerInventory inventory = player.getInventory();
        // 打开了箱子/工作台之类的容器时，槽位编号属于另一个 ScreenHandler，不能按玩家背包算
        PlayerScreenHandler handler = player.playerScreenHandler;
        if (player.currentScreenHandler != handler) {
            return false;
        }

        int screenSlot = findScreenSlot(handler, inventory, inventoryIndex);
        if (screenSlot < 0) {
            return false;
        }

        // 换完之后这一格可能空出来。它是当前选中格的话，主手在 IPN 眼里就是「武器用完了」，
        // 它会在本 tick 末尾从背包里把武器塞回来，正好抵消这次换手——先打个招呼（见 IpnCompat）
        return swapWithHand(mc, player, handler, screenSlot, hotbarSlot);
    }

    /** 将指定屏幕槽与副手交换；必要时通知 IPN 忽略本次变更。 */
    public static boolean swapWithOffhand(MinecraftClient mc, ClientPlayerEntity player,
                                          ScreenHandler handler, int screenSlot) {
        return swapWithHand(mc, player, handler, screenSlot, PlayerInventory.OFF_HAND_SLOT);
    }

    static HotbarSwap temporarilySwapHotbar(MinecraftClient mc, ClientPlayerEntity player,
                                            int inventoryIndex, int hotbarSlot) {
        PlayerInventory inventory = player.getInventory();
        ItemStack original = inventory.getStack(hotbarSlot).copy();
        ItemStack replacement = inventory.getStack(inventoryIndex);
        HotbarSwap swap = new HotbarSwap(inventoryIndex, hotbarSlot, original, replacement.copy());
        return swapWithHotbar(mc, player, inventoryIndex, hotbarSlot) ? swap : null;
    }

    record HotbarSwap(int inventoryIndex, int hotbarSlot, ItemStack original, ItemStack replacement) {
        /**
         * 返回 false 表示暂时无法执行，调用方可重试。槽位被玩家改动时放弃自动换回，
         * 避免移动后来放进这两格的物品。
         */
        boolean finish(MinecraftClient mc, ClientPlayerEntity player) {
            PlayerInventory inventory = player.getInventory();
            ItemStack stored = inventory.getStack(inventoryIndex);
            ItemStack held = inventory.getStack(hotbarSlot);
            if (ItemStack.areEqual(held, original) && ItemStack.areEqual(stored, replacement)) {
                return true;
            }
            if (!ItemStack.areEqual(stored, original) || !matchesTemporaryStack(held)) {
                LOGGER.warn("[OneSwap] Temporary hotbar swap slots changed; leaving the inventory as it is");
                return true;
            }
            return swapWithHotbar(mc, player, inventoryIndex, hotbarSlot);
        }

        private boolean matchesTemporaryStack(ItemStack held) {
            if (ItemStack.areEqual(held, replacement)) {
                return true;
            }
            if (!replacement.isDamageable()) {
                return false;
            }
            if (held.isEmpty()) {
                return true; // 临时武器可能在该次攻击中损坏。
            }
            if (!held.isOf(replacement.getItem())) {
                return false;
            }
            ItemStack beforeWear = held.copy();
            beforeWear.setDamage(replacement.getDamage());
            return ItemStack.areEqual(beforeWear, replacement);
        }
    }

    /** SWAP 执行后检查客户端两格均已换位。服务端仍可能随后修正。 */
    private static boolean swapWithHand(MinecraftClient mc, ClientPlayerEntity player,
                                        ScreenHandler handler, int screenSlot, int handIndex) {
        if (mc.interactionManager == null || player.currentScreenHandler != handler || !validSlot(handler, screenSlot)) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        Slot source = handler.getSlot(screenSlot);
        if (source.inventory == inventory && source.getIndex() == handIndex) {
            return false;
        }
        ItemStack sourceBefore = source.getStack().copy();
        ItemStack handBefore = inventory.getStack(handIndex).copy();
        if (!canExchange(source, player, sourceBefore, handBefore)) {
            return false;
        }
        if (ItemStack.areEqual(sourceBefore, handBefore)) {
            return true;
        }
        mc.interactionManager.clickSlot(handler.syncId, screenSlot, handIndex, SlotActionType.SWAP, player);
        if (!ItemStack.areEqual(inventory.getStack(handIndex), sourceBefore)
                || !ItemStack.areEqual(source.getStack(), handBefore)) {
            return false;
        }
        if (sourceBefore.isEmpty()) {
            keepEmptyHand(inventory, handIndex);
        }
        return true;
    }

    /**
     * 在玩家背包的 ScreenHandler 里找出某个物品栏索引对应的槽位编号，找不到返回 -1。
     *
     * <p>不写死 9 / 36 这些偏移：直接按「同一个 Inventory 实例 + 同一个 index」匹配，
     * 这样护甲槽、副手槽不会被误认。{@link ElytraSwapper} 用它定位胸甲槽，故公开。</p>
     */
    public static int findScreenSlot(PlayerScreenHandler handler, PlayerInventory inventory, int inventoryIndex) {
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (slot.inventory == inventory && slot.getIndex() == inventoryIndex) {
                return i;
            }
        }
        return -1;
    }
}
