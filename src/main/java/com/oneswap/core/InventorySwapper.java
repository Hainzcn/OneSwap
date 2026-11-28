package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;

/**
 * 背包路径的换锤：当快捷栏里没有锤、但主背包里有锤时，用一次原始的「与快捷栏交换」
 * 点击把锤换到手边。
 *
 * <p>和 {@link SlotSwitcher} 的区别：那条路只改 selectedSlot（不动物品），这条路会真的
 * 移动物品，所以必须由服务器认可——走 {@code clickSlot(..., SlotActionType.SWAP, ...)}，
 * 行为等价于按住数字键点背包里的物品。</p>
 *
 * <p>为什么还能秒切：{@code clickSlot} 会先在客户端本地执行一遍（{@code ScreenHandler.onSlotClick}），
 * 然后才发 {@code ClickSlotC2SPacket}。客户端本地换完，本次攻击的客户端预测用的就是锤；
 * 服务器按包序先处理换物品、再处理攻击，用的也是锤。而属性修饰符要等 tick 结束时的
 * 装备变更收集才刷新，所以伤害/攻速仍然是旧武器的——和快捷栏路径同一个原理。</p>
 */
public final class InventorySwapper {
    private InventorySwapper() {
    }

    /**
     * 把主背包里 index 处的物品与「当前选中的快捷栏槽位」交换。
     *
     * @return true 表示客户端本地已完成交换（攻击可以继续）
     */
    public static boolean swapIntoSelectedSlot(MinecraftClient mc, ClientPlayerEntity player, int inventoryIndex) {
        if (mc == null || player == null || mc.interactionManager == null) {
            return false;
        }
        if (inventoryIndex < WeaponScanner.HOTBAR_SIZE || inventoryIndex >= PlayerInventory.MAIN_SIZE) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        ItemStack moving = inventory.getStack(inventoryIndex);
        if (moving.isEmpty()) {
            return false;
        }
        // 交换后 moving 这个 Instack 实例可能已被就地改动，先把物品类型存下来再比较
        net.minecraft.item.Item movingItem = moving.getItem();

        // 打开了箱子/工作台之类的容器时，槽位编号属于另一个 ScreenHandler，不能按玩家背包算
        PlayerScreenHandler handler = player.playerScreenHandler;
        if (player.currentScreenHandler != handler) {
            return false;
        }

        int screenSlot = findScreenSlot(handler, inventory, inventoryIndex);
        if (screenSlot < 0) {
            return false;
        }

        int hotbar = inventory.getSelectedSlot();
        mc.interactionManager.clickSlot(handler.syncId, screenSlot, hotbar, SlotActionType.SWAP, player);

        // 本地预测应当已经把锤换到选中的快捷栏格；没换成功就别声称完成，避免后续逻辑错位
        ItemStack nowHeld = inventory.getStack(hotbar);
        return !nowHeld.isEmpty() && nowHeld.isOf(movingItem);
    }

    /**
     * 在玩家背包的 ScreenHandler 里找出某个物品栏索引对应的槽位编号。
     *
     * <p>不写死 9 / 36 这些偏移：直接按「同一个 Inventory 实例 + 同一个 index」匹配，
     * 这样护甲槽、副手槽不会被误认。</p>
     */
    private static int findScreenSlot(PlayerScreenHandler handler, PlayerInventory inventory, int inventoryIndex) {
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (slot.inventory == inventory && slot.getIndex() == inventoryIndex) {
                return i;
            }
        }
        return -1;
    }
}
