package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;

/**
 * 背包路径的秒切：当快捷栏里没有目标武器、但主背包里有的时候，用一次原始的「与快捷栏交换」
 * 点击把武器换到手边。重锤与长矛两条路径共用这套操作。
 *
 * <p>和 {@link SlotSwitcher} 的区别：那条路只改 selectedSlot（不动物品），这条路会真的
 * 移动物品，所以必须由服务器认可——走 {@code clickSlot(..., SlotActionType.SWAP, ...)}，
 * 行为等价于按住数字键点背包里的物品。</p>
 *
 * <p>为什么还能秒切：{@code clickSlot} 会先在客户端本地执行一遍（{@code ScreenHandler.onSlotClick}），
 * 然后才发 {@code ClickSlotC2SPacket}。客户端本地换完，本次攻击的客户端预测用的就是新武器；
 * 服务器按包序先处理换物品、再处理攻击，用的也是新武器。而属性修饰符要等 tick 结束时的
 * 装备变更收集才刷新，所以伤害/攻速仍然是旧武器的——和快捷栏路径同一个原理。</p>
 */
public final class InventorySwapper {
    private InventorySwapper() {
    }

    /**
     * 把主背包里 index 处的物品与「当前选中的快捷栏槽位」交换。
     *
     * <p>向前换出用这个：要求来源非空，并要求交换后选中槽里确实躺着那件物品，
     * 否则不声称成功，避免后续逻辑错位。</p>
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

        int hotbar = inventory.getSelectedSlot();
        if (!swapWithHotbar(mc, player, inventoryIndex, hotbar)) {
            return false;
        }

        // 本地预测应当已经把武器换到选中的快捷栏格；没换成功就别声称完成
        ItemStack nowHeld = inventory.getStack(hotbar);
        return !nowHeld.isEmpty() && nowHeld.isOf(movingItem);
    }

    /**
     * 把主背包 index 处的物品与指定的快捷栏格交换（{@code button} = 快捷栏序号）。
     *
     * <p>{@link SlotActionType#SWAP} 用的是「数字键序号」而不是当前选中格，所以换回时
     * 可以指定当初换出去的那一格，不受玩家中途滚轮的影响。不做非空校验、不校验结果：
     * 换回时背包格可能已经是空栈（原来手持空手），那种情况也必须能照常换回。</p>
     *
     * @return true 表示点击包已经发出（客户端本地也已执行）
     */
    public static boolean swapWithHotbar(MinecraftClient mc, ClientPlayerEntity player,
                                         int inventoryIndex, int hotbarSlot) {
        if (mc == null || player == null || mc.interactionManager == null) {
            return false;
        }
        if (inventoryIndex < WeaponScanner.HOTBAR_SIZE || inventoryIndex >= PlayerInventory.MAIN_SIZE) {
            return false;
        }
        if (hotbarSlot < 0 || hotbarSlot >= WeaponScanner.HOTBAR_SIZE) {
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

        mc.interactionManager.clickSlot(handler.syncId, screenSlot, hotbarSlot, SlotActionType.SWAP, player);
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
