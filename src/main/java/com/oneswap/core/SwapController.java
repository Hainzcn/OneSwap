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

        if (target < 0 || target == current) {
            return false;
        }
        if (!SlotSwitcher.switchTo(mc, player, target)) {
            return false;
        }

        returnSlot = current;
        returnKind = kind;
        awaitingReturn = true;
        swappedForAttack = true;
        return true;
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

        int delay = Math.max(0, cfg.returnDelayTicks);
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
        ReturnScheduler.cancel();
    }
}
