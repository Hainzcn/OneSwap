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
 *
 * <p>调度器只有一格，但重锤与长矛两条路都可能挂一次回切，所以要记下<b>是谁挂的</b>：
 * 长矛那条允许被下一次点击提前催熟（{@link #fireIfPending}），重锤那条不行。</p>
 */
public final class ReturnScheduler {
    /** 这次回切属于哪条路径。 */
    public enum Owner {
        /** 重锤：剑/斧 → 锤之后切回。 */
        MACE,
        /** 长矛：突进之后切回。 */
        SPEAR
    }

    private static long deadlineNanos = -1L;
    private static int expectedSlot = -1;
    private static int targetSlot = -1;
    private static Owner owner;

    private ReturnScheduler() {
    }

    public static void schedule(int delayMs, int currentSlot, int backToSlot, Owner forWhom) {
        expectedSlot = currentSlot;
        targetSlot = backToSlot;
        owner = forWhom;
        deadlineNanos = System.nanoTime() + Math.max(0, delayMs) * 1_000_000L;
    }

    public static void cancel() {
        deadlineNanos = -1L;
        expectedSlot = -1;
        targetSlot = -1;
        owner = null;
    }

    public static boolean isPending() {
        return deadlineNanos >= 0L;
    }

    /** 挂起中的回切是不是这条路径挂的。没有挂起时返回 false。 */
    public static boolean isPendingFor(Owner which) {
        return deadlineNanos >= 0L && owner == which;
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
     * <p>长矛路径用它把「还留在手上的长矛」提前换回去：回切延迟是为了让突进的挥击动画
     * 在长矛上播完，但如果玩家在这几十毫秒里又点了一下，那一下本来就该从原武器出发，
     * 不能因为回切还没到期就把点击吃掉。</p>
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
