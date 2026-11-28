package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

/**
 * 攻击后的回切调度器。
 *
 * <p>用毫秒（内部存纳秒截止时间）而不是 tick 计数：1 tick 固定 50ms，
 * 用它做抖动单位会让可选延迟只能是 0/50/100/150ms 这种台阶。改成时间戳后，
 * 抖动区间可以细到 0–150ms 里的任意值。</p>
 *
 * <p>代价是必须每帧检查一次：{@link #poll} 由 WorldRenderEvents.START_MAIN 每帧调用，
 * 分辨率等于帧率；tick 事件里也调一次作为兜底（例如世界没渲染时的极端情况）。</p>
 */
public final class ReturnScheduler {
    private static long deadlineNanos = -1L;
    private static int expectedSlot = -1;
    private static int targetSlot = -1;

    private ReturnScheduler() {
    }

    public static void schedule(int delayMs, int currentSlot, int backToSlot) {
        expectedSlot = currentSlot;
        targetSlot = backToSlot;
        deadlineNanos = System.nanoTime() + Math.max(0, delayMs) * 1_000_000L;
    }

    public static void cancel() {
        deadlineNanos = -1L;
        expectedSlot = -1;
        targetSlot = -1;
    }

    public static boolean isPending() {
        return deadlineNanos >= 0L;
    }

    public static void poll(MinecraftClient mc) {
        if (deadlineNanos < 0L || System.nanoTime() < deadlineNanos) {
            return;
        }
        fire(mc);
    }

    /**
     * 无条件立即执行尚未到期的回切（当前槽位仍是换出去的那一格时才执行）。
     *
     * <p>目前没有调用方：长矛与重锤在回切挂起期间都不再触发换槽（见
     * {@code SwapController#onPreSpearAttack} 的 pending 判断），等着它自然到期即可。</p>
     */
    public static boolean fireIfPending(MinecraftClient mc) {
        if (deadlineNanos < 0L) {
            return false;
        }
        return fire(mc);
    }

    private static boolean fire(MinecraftClient mc) {
        ClientPlayerEntity player = mc == null ? null : mc.player;
        if (player == null || mc.world == null) {
            cancel();
            return false;
        }

        int slot = targetSlot;
        int expected = expectedSlot;
        cancel();

        if (slot < 0 || slot > WeaponScanner.HOTBAR_SIZE - 1) {
            return false;
        }
        // 玩家在这期间自己换了槽，就不要硬把他拽回去
        if (expected >= 0 && player.getInventory().getSelectedSlot() != expected) {
            return false;
        }
        return SlotSwitcher.switchTo(mc, player, slot);
    }
}
