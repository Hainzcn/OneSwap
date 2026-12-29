package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.world.World;

import java.util.concurrent.TimeUnit;

/** 攻击后按毫秒回切选中槽，只有玩家仍选中临时槽时才执行。 */
public final class ReturnScheduler {
    enum Owner {
        MACE, SPEAR
    }

    private record Pending(ClientPlayerEntity player, World world, Owner owner,
                           int expectedSlot, int targetSlot, long deadlineNanos) {
    }

    private static Pending pending;

    private ReturnScheduler() {
    }

    static void restore(MinecraftClient mc, Owner owner, int expectedSlot, int targetSlot, int delayMs) {
        ClientPlayerEntity player = mc.player;
        if (player == null || !player.isAlive() || expectedSlot == targetSlot
                || player.getInventory().getSelectedSlot() != expectedSlot) {
            return;
        }
        if (delayMs <= 0) {
            SlotSwitcher.switchTo(mc, player, targetSlot);
            return;
        }
        pending = new Pending(player, player.getEntityWorld(), owner, expectedSlot, targetSlot,
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs));
    }

    static void cancel() {
        pending = null;
    }

    /** 检测到已选中其他格时取消当前回切。 */
    static Owner pendingOwner(ClientPlayerEntity player) {
        if (pending != null && (pending.player() != player || pending.world() != player.getEntityWorld()
                || !player.isAlive() || player.getInventory().getSelectedSlot() != pending.expectedSlot())) {
            cancel();
        }
        return pending == null ? null : pending.owner();
    }

    public static void poll(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        if (player == null || mc.world == null) {
            cancel();
        } else if (mc.interactionManager != null && pendingOwner(player) != null
                && (!OneSwapConfig.get().enabled || System.nanoTime() - pending.deadlineNanos() >= 0)) {
            int target = pending.targetSlot();
            cancel();
            SlotSwitcher.switchTo(mc, player, target);
        }
    }
}
