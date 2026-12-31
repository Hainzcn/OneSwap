package com.oneswap.core;

import com.oneswap.OneSwapClient;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import org.slf4j.Logger;

/** 执行需要服务端确认的背包槽位交换；槽位判定见 {@link SlotLookup}。 */
public final class InventorySwapper {
    private static final Logger LOGGER = OneSwapClient.LOGGER;

    /** 创造模式权威设槽包接受的屏幕槽位范围：玩家自己的 1..45 号槽。 */
    private static final int CREATIVE_MIN_SLOT = 1;
    private static final int CREATIVE_MAX_SLOT = 45;

    private InventorySwapper() {
    }

    /** 将光标物品放回主背包；空间不足时保留在光标上。 */
    public static boolean returnCursorToInventory(MinecraftClient mc, ClientPlayerEntity player,
                                                  ScreenHandler handler) {
        ItemStack cursor = handler.getCursorStack();
        if (cursor.isEmpty()) {
            return true;
        }
        PlayerInventory inventory = player.getInventory();
        int target = findEmptyStorageSlot(handler, inventory, cursor);
        if (target < 0) {
            LOGGER.warn("[OneSwap] Cursor still holds {} x{}, no free main-inventory slot to put it back; leaving it on the cursor",
                    cursor.getItem(), cursor.getCount());
            return false;
        }
        if (player.isInCreativeMode()) {
            // 权威设槽包的编号只对应玩家背包界面；换了容器就一格都别动
            if (handler != player.playerScreenHandler) {
                return false;
            }
            // 光标上那摞往往只是客户端克隆（服务端光标是空的），点击会被理解成「从空格取东西」，
            // 物品就在这一来一回里没了。改成直接设槽位，服务端照单全收
            setCreativeSlot(mc, handler, target, cursor.copy());
            handler.setCursorStack(ItemStack.EMPTY);
            return true;
        }
        pickUp(mc, player, handler, target);
        // 点击之后光标上是一个新实例，必须重新取一次
        ItemStack remaining = handler.getCursorStack();
        if (!remaining.isEmpty()) {
            // 只合并进去一部分，剩下的还得找空格（同样只找主背包）
            int rest = findEmptyStorageSlot(handler, inventory, remaining);
            if (rest >= 0) {
                pickUp(mc, player, handler, rest);
            }
        }
        ItemStack left = handler.getCursorStack();
        if (!left.isEmpty()) {
            LOGGER.warn("[OneSwap] {} x{} left on the cursor (inventory full), handing it over to vanilla",
                    left.getItem(), left.getCount());
            return false;
        }
        return true;
    }

    /**
     * 创造模式直接设槽：本地先对齐，再发权威设槽包。
     *
     * <p>只对「玩家自己的背包界面」有意义：服务端那份槽位编号永远是玩家背包界面的编号，
     * 开着箱子/工作台时两套编号对不上，硬设会写到别的格里。门禁统一放在调用点。</p>
     */
    private static void setCreativeSlot(MinecraftClient mc, ScreenHandler handler, int screenSlot, ItemStack stack) {
        handler.getSlot(screenSlot).setStack(stack.copy());
        mc.interactionManager.clickCreativeStack(stack.copy(), screenSlot);
    }

    /** 权威设槽包接受的槽位范围：玩家自己的 1..45 号屏幕槽，且必须开着玩家背包界面。 */
    private static boolean canSetCreativeSlot(ClientPlayerEntity player, ScreenHandler handler, int screenSlot) {
        return player.isInCreativeMode() && handler == player.playerScreenHandler
                && screenSlot >= CREATIVE_MIN_SLOT && screenSlot <= CREATIVE_MAX_SLOT;
    }

    /** 交换玩家界面的两个槽位，并检查本地交换结果。 */
    public static boolean swapSlots(MinecraftClient mc, ClientPlayerEntity player,
                                    PlayerScreenHandler handler, int slotA, int slotB) {
        if (mc.interactionManager == null || player.currentScreenHandler != handler
                || !handler.getCursorStack().isEmpty() || slotA == slotB
                || !SlotLookup.validSlot(handler, slotA) || !SlotLookup.validSlot(handler, slotB)) {
            return false;
        }
        Slot first = handler.getSlot(slotA);
        Slot second = handler.getSlot(slotB);
        ItemStack a = first.getStack().copy();
        ItemStack b = second.getStack().copy();
        if (!SlotLookup.canExchange(first, player, a, b) || !SlotLookup.canExchange(second, player, b, a)) {
            return false;
        }
        if (ItemStack.areEqual(a, b)) {
            return true;
        }
        boolean creative = player.isInCreativeMode();
        if (creative) {
            if (!canSetCreativeSlot(player, handler, slotA) || !canSetCreativeSlot(player, handler, slotB)) {
                return false;
            }
            setCreativeSlot(mc, handler, slotA, b);
            setCreativeSlot(mc, handler, slotB, a);
        } else if (!swapByPickup(mc, player, handler, slotA, slotB, first, second, a, b)) {
            return false;
        }
        if (!ItemStack.areEqual(first.getStack(), b) || !ItemStack.areEqual(second.getStack(), a)
                || !handler.getCursorStack().isEmpty()) {
            LOGGER.warn("[OneSwap] Slot swap did not complete locally");
            return false;
        }
        if (!creative) {
            keepEmptyHand(player, first, b);
            keepEmptyHand(player, second, a);
        }
        return true;
    }

    /** 两次 PICKUP：先把 A 拿到光标，再与 B 互换，最后把 B 的旧物放回 A。 */
    private static boolean swapByPickup(MinecraftClient mc, ClientPlayerEntity player, ScreenHandler handler,
                                        int slotA, int slotB, Slot first, Slot second, ItemStack a, ItemStack b) {
        pickUp(mc, player, handler, slotA);
        if (!first.getStack().isEmpty() || !ItemStack.areEqual(handler.getCursorStack(), a)) {
            return false;
        }
        pickUp(mc, player, handler, slotB);
        if (!ItemStack.areEqual(second.getStack(), a) || !ItemStack.areEqual(handler.getCursorStack(), b)) {
            // 第二步没成立：把光标上那份放回 A，别让物品悬在光标上
            if (first.getStack().isEmpty() && ItemStack.areEqual(second.getStack(), b)
                    && ItemStack.areEqual(handler.getCursorStack(), a)) {
                pickUp(mc, player, handler, slotA);
            }
            return false;
        }
        if (!b.isEmpty()) {
            pickUp(mc, player, handler, slotA);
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

    /**
     * 主背包里第一个空的、放得下这摞东西的格子（屏幕槽位号）。
     *
     * <p>只认主背包：快捷栏与副手要留给玩家的主动操作。</p>
     */
    private static int findEmptyStorageSlot(ScreenHandler handler, PlayerInventory inventory, ItemStack moving) {
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (SlotLookup.isStorageSlot(slot, inventory) && !OffhandCoordinator.reserved(slot.getIndex())
                    && slot.getStack().isEmpty() && slot.canInsert(moving)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 将主背包槽与指定快捷栏槽交换，并标记可能被 IPN 补充的空手槽。
     *
     * <p>换完之后这一格可能空出来。它是当前选中格的话，主手在 IPN 眼里就是「武器用完了」，
     * 它会在本 tick 末尾从背包里把武器塞回来，正好抵消这次换手——所以交换要通知 IPN。</p>
     */
    public static boolean swapWithHotbar(MinecraftClient mc, ClientPlayerEntity player,
                                         int inventoryIndex, int hotbarSlot) {
        int screenSlot = hotbarSource(player, inventoryIndex, hotbarSlot);
        return screenSlot >= 0 && swapWithHand(mc, player, player.playerScreenHandler, screenSlot, hotbarSlot);
    }

    static boolean canSwapWithHotbar(MinecraftClient mc, ClientPlayerEntity player, int inventoryIndex, int hotbarSlot) {
        int slot = hotbarSource(player, inventoryIndex, hotbarSlot);
        return slot >= 0 && canSwapWithHand(mc, player, player.playerScreenHandler, slot, hotbarSlot);
    }

    private static int hotbarSource(ClientPlayerEntity player, int inventoryIndex, int hotbarSlot) {
        if (inventoryIndex < PlayerInventory.HOTBAR_SIZE || inventoryIndex >= PlayerInventory.MAIN_SIZE
                || !PlayerInventory.isValidHotbarIndex(hotbarSlot)) {
            return -1;
        }
        PlayerScreenHandler handler = player.playerScreenHandler;
        return player.currentScreenHandler == handler ? SlotLookup.screenSlot(handler, player.getInventory(), inventoryIndex) : -1;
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
        enum State { ACTIVE, RESTORED, CHANGED }

        State state(PlayerInventory inventory) {
            ItemStack stored = inventory.getStack(inventoryIndex);
            ItemStack held = inventory.getStack(hotbarSlot);
            if (ItemStack.areEqual(held, original) && matchesTemporaryStack(stored)) {
                return State.RESTORED;
            }
            return ItemStack.areEqual(stored, original) && matchesTemporaryStack(held) ? State.ACTIVE : State.CHANGED;
        }

        /** 只有借位仍归本次操作且交换暂时失败时重试。 */
        boolean finish(MinecraftClient mc, ClientPlayerEntity player) {
            return switch (state(player.getInventory())) {
                case ACTIVE -> swapWithHotbar(mc, player, inventoryIndex, hotbarSlot);
                case RESTORED -> true;
                case CHANGED -> {
                    LOGGER.warn("[OneSwap] Temporary hotbar swap slots changed; leaving the inventory as it is");
                    yield true;
                }
            };
        }

        private boolean matchesTemporaryStack(ItemStack held) {
            if (ItemStack.areEqual(held, replacement)) {
                return true;
            }
            if (!replacement.isDamageable()) {
                return false;
            }
            if (held.isEmpty()) {
                return true; // 临时武器可能在该次攻击中损坏
            }
            if (!held.isOf(replacement.getItem())) {
                return false;
            }
            ItemStack beforeWear = held.copy();
            beforeWear.setDamage(replacement.getDamage());
            return ItemStack.areEqual(beforeWear, replacement);
        }
    }

    private static boolean canSwapWithHand(MinecraftClient mc, ClientPlayerEntity player,
                                        ScreenHandler handler, int screenSlot, int handIndex) {
        if (mc.interactionManager == null || player.currentScreenHandler != handler
                || !handler.getCursorStack().isEmpty() || !SlotLookup.validSlot(handler, screenSlot)) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        Slot source = handler.getSlot(screenSlot);
        if (source.inventory == inventory && source.getIndex() == handIndex) {
            return false;
        }
        return SlotLookup.canExchange(source, player, source.getStack(), inventory.getStack(handIndex));
    }

    /** SWAP 执行后检查客户端两格均已换位。服务端仍可能随后修正。 */
    private static boolean swapWithHand(MinecraftClient mc, ClientPlayerEntity player,
                                        ScreenHandler handler, int screenSlot, int handIndex) {
        if (!canSwapWithHand(mc, player, handler, screenSlot, handIndex)) return false;
        PlayerInventory inventory = player.getInventory();
        Slot source = handler.getSlot(screenSlot);
        ItemStack sourceBefore = source.getStack().copy();
        ItemStack handBefore = inventory.getStack(handIndex).copy();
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
}
