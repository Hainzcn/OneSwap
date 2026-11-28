package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

/**
 * 攻击后的回切调度器。
 *
 * <p>用 tick 计数而不是毫秒时间戳：客户端 tick 会被卡顿拉长，用毫秒会在掉帧时提前/延后，
 * 而秒切对“第几个 tick”敏感。0 表示攻击方法返回时立刻切回。</p>
 */
public final class ReturnScheduler {
    private static int remainingTicks = -1;
    private static int expectedSlot = -1;
    private static int targetSlot = -1;

    private ReturnScheduler() {
    }

    public static void schedule(int delayTicks, int currentSlot, int backToSlot) {
        remainingTicks = Math.max(0, delayTicks);
        expectedSlot = currentSlot;
        targetSlot = backToSlot;
    }

    public static void cancel() {
        remainingTicks = -1;
        expectedSlot = -1;
        targetSlot = -1;
    }

    public static boolean isPending() {
        return remainingTicks >= 0;
    }

    public static void tick(MinecraftClient mc) {
        if (remainingTicks < 0) {
            return;
        }
        ClientPlayerEntity player = mc.player;
        if (player == null || mc.world == null) {
            cancel();
            return;
        }
        if (remainingTicks > 0) {
            remainingTicks--;
            return;
        }

        int slot = targetSlot;
        int expected = expectedSlot;
        cancel();

        if (slot < 0 || slot > WeaponScanner.HOTBAR_SIZE - 1) {
            return;
        }
        // 玩家在这期间自己换了槽，就不要硬把他拽回去
        if (expected >= 0 && player.getInventory().getSelectedSlot() != expected) {
            return;
        }
        SlotSwitcher.switchTo(mc, player, slot);
    }
}
