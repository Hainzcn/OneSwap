package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;

/**
 * 秒切的状态机。
 *
 * <p>一次完整的秒切只有两步：</p>
 * <ol>
 *   <li>攻击方法 HEAD：把主手换成锤子，并立刻同步槽位（此时攻击包还没发出去）；</li>
 *   <li>攻击方法 RETURN：攻击包已经带着锤子发出去了，再把槽位换回来。</li>
 * </ol>
 *
 * <p>服务端处理攻击时主手是锤子，但属性修饰符还停留在上个 tick 的剑上，
 * 于是伤害/攻速取剑、附魔取锤，这就是秒切。</p>
 */
public final class SwapController {
    private static final SwapController INSTANCE = new SwapController();

    /** 本次攻击是否已经临时换过槽（跨 HEAD/RETURN 传递）。 */
    private boolean swappedForAttack;
    private int returnSlot = -1;
    private WeaponKind returnKind = WeaponKind.OTHER;
    private boolean awaitingReturn;
    /** 本次攻击是否走了「从背包换锤」这条路（需要在攻击后立刻换回）。 */
    private boolean inventorySwap;
    /** 被换进选中的那件背包物品的索引，用于原路换回。 */
    private int inventorySlotIndex = -1;

    private SwapController() {
    }

    public static SwapController getInstance() {
        return INSTANCE;
    }

    /**
     * 攻击开始时调用。返回 true 表示已经换过槽，RETURN 阶段需要还原。
     */
    public boolean onPreAttack(MinecraftClient mc, ClientPlayerEntity player) {
        swappedForAttack = false;
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || player == null || mc == null || mc.world == null) {
            return false;
        }

        // 触发门禁：重锤只有在下落达到阈值时才能打出暴击，站地面切锤没有意义。
        // 关闭该项后才允许在地面切锤（用破甲/密度打基础伤害）。
        if (cfg.onlySwapWhenFalling && !WeaponScanner.isFalling(player)) {
            return false;
        }

        PlayerInventory inventory = player.getInventory();
        int current = inventory.getSelectedSlot();
        if (current < 0 || current >= WeaponScanner.HOTBAR_SIZE) {
            return false;
        }

        ItemStack held = player.getMainHandStack();
        WeaponKind kind = WeaponScanner.kindOf(held);

        // 已经切到锤子、等待回切的那一次攻击，不要再次触发
        if (kind == WeaponKind.MACE && awaitingReturn) {
            return false;
        }

        int target = -1;
        if (kind == WeaponKind.SWORD && cfg.swordToMace) {
            target = WeaponScanner.findMaceSlot(player, inventory);
        } else if (kind == WeaponKind.AXE && cfg.axeToMace) {
            target = WeaponScanner.findMaceSlot(player, inventory);
        }

        if (target >= 0 && target != current) {
            // 路径 1：快捷栏里就有锤，只改选中槽位，不动物品
            if (!SlotSwitcher.switchTo(mc, player, target)) {
                return false;
            }
            returnSlot = current;
            returnKind = kind;
            awaitingReturn = true;
            swappedForAttack = true;
            return true;
        }

        // 路径 2：快捷栏没有锤，主背包里有锤——用一次「与快捷栏交换」的点击把锤换上来
        boolean wantsSwap = (kind == WeaponKind.SWORD && cfg.swordToMace)
                || (kind == WeaponKind.AXE && cfg.axeToMace);
        if (cfg.inventoryMaceSwap && wantsSwap) {
            int invIndex = WeaponScanner.findMaceInInventory(player, inventory);
            if (invIndex >= 0 && InventorySwapper.swapIntoSelectedSlot(mc, player, invIndex)) {
                inventorySwap = true;
                inventorySlotIndex = invIndex;
                returnSlot = current;
                returnKind = kind;
                swappedForAttack = true;
                return true;
            }
        }
        return false;
    }

    /**
     * 攻击结束时调用。此时攻击包已经发出，可以安全回切。
     */
    public void onPostAttack(MinecraftClient mc, ClientPlayerEntity player, boolean swapped) {
        if (!swapped || !swappedForAttack) {
            swappedForAttack = false;
            return;
        }
        swappedForAttack = false;

        // 路径 2 的还原：必须立刻换回去，不能等抖动延迟。
        // 物品被挪到背包里的时间越长，玩家中途手动整理背包或断线的风险越大。
        if (inventorySwap) {
            inventorySwap = false;
            int idx = inventorySlotIndex;
            inventorySlotIndex = -1;
            returnSlot = -1;
            returnKind = WeaponKind.OTHER;
            awaitingReturn = false;
            if (player != null && idx >= 0) {
                InventorySwapper.swapIntoSelectedSlot(mc, player, idx);
            }
            return;
        }

        OneSwapConfig cfg = OneSwapConfig.get();
        int backTo = returnSlot;
        WeaponKind kind = returnKind;
        returnSlot = -1;
        returnKind = WeaponKind.OTHER;
        awaitingReturn = false;

        if (player == null || backTo < 0 || backTo >= WeaponScanner.HOTBAR_SIZE) {
            return;
        }

        boolean allowed = (kind == WeaponKind.SWORD && cfg.maceToSword)
                || (kind == WeaponKind.AXE && cfg.maceToAxe)
                || kind == WeaponKind.OTHER;
        if (!allowed) {
            // 配置为不回切：保持锤子在手
            return;
        }

        int delay = cfg.effectiveDelayMs();
        if (delay == 0) {
            SlotSwitcher.switchTo(mc, player, backTo);
        } else {
            ReturnScheduler.schedule(delay, player.getInventory().getSelectedSlot(), backTo);
        }
    }

    /** 世界切换、断线、死亡时清空状态，避免把状态带到下一个场景。 */
    public void reset() {
        swappedForAttack = false;
        returnSlot = -1;
        returnKind = WeaponKind.OTHER;
        awaitingReturn = false;
        inventorySwap = false;
        inventorySlotIndex = -1;
        ReturnScheduler.cancel();
    }
}
