package com.oneswap.core;

import com.oneswap.config.ActionTiming;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.world.World;

import java.util.concurrent.TimeUnit;

/** 同时只允许一个临时选槽。新的交互先结算旧回切，手动选槽优先。 */
public final class ReturnScheduler {
    enum State { WAIT, RESTORE, CANCEL }

    record Selection(int expected, int target, long deadline) {
        State evaluate(int selected, long now, boolean finish) {
            if (selected != expected || target == expected) {
                return State.CANCEL;
            }
            return finish || now - deadline >= 0 ? State.RESTORE : State.WAIT;
        }
    }

    private record Pending(ClientPlayerEntity player, World world, ActionTiming timing, boolean cheats, Selection selection) {
    }

    private static Pending pending;

    private ReturnScheduler() {
    }

    static void restore(MinecraftClient mc, ActionTiming timing, int expected, int target) {
        ClientPlayerEntity player = mc.player;
        if (player == null || expected == target || player.getInventory().getSelectedSlot() != expected) {
            return;
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        long delay = TimeUnit.MILLISECONDS.toNanos(timing.sampleMs(cfg));
        pending = new Pending(player, mc.world, timing, cfg.cheatsActive(),
                new Selection(expected, target, System.nanoTime() + delay));
        poll(mc);
    }

    static boolean pending() {
        return pending != null;
    }

    static void cancel() {
        pending = null;
    }

    static ActionTiming beforeCombat(MinecraftClient mc) {
        return update(mc, pending != null && pending.timing() == ActionTiming.UTILITY);
    }

    static void finish(MinecraftClient mc) {
        update(mc, true);
    }

    public static void poll(MinecraftClient mc) {
        update(mc, false);
    }

    private static ActionTiming update(MinecraftClient mc, boolean finish) {
        ClientPlayerEntity player = mc.player;
        if (pending == null) {
            return null;
        }
        if (pending.player() != player || pending.world() != mc.world || !player.isAlive()) {
            cancel();
            return null;
        }
        Selection selection = pending.selection();
        OneSwapConfig cfg = OneSwapConfig.get();
        boolean settle = finish || !cfg.enabled || cfg.cheatsActive() != pending.cheats();
        State state = selection.evaluate(player.getInventory().getSelectedSlot(), System.nanoTime(), settle);
        if (state == State.WAIT || state == State.RESTORE && mc.interactionManager == null) {
            return pending.timing();
        }
        cancel();
        if (state == State.RESTORE) {
            SlotSwitcher.switchTo(mc, player, selection.target());
        }
        return null;
    }
}
