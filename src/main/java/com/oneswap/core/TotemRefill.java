package com.oneswap.core;

import com.oneswap.config.ActionTiming;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.concurrent.TimeUnit;

/** 一次本地激活事件最多发出一次副手 SWAP。手动补位与自动补位使用相同的槽位检查。 */
public final class TotemRefill {
    enum HandState { EMPTY, TOTEM, OTHER }
    enum Step { WAIT, REFILL, OCCUPIED, DONE, EXPIRED }

    static final class Request {
        private final long deadline;
        private int ticks;
        private boolean sawEmpty;

        Request(long deadline) {
            this.deadline = deadline;
        }

        static Step manual(HandState hand) {
            return hand == HandState.EMPTY ? Step.REFILL : Step.OCCUPIED;
        }

        Step advance(long now, HandState hand, boolean busy) {
            if (++ticks > 20) {
                return Step.EXPIRED;
            }
            if (busy) {
                return Step.WAIT;
            }
            if (hand == HandState.TOTEM) {
                // 状态事件可能早于槽位同步。已观察到空手后出现的新图腾不再属于本次激活。
                return sawEmpty || ticks >= 8 ? Step.DONE : Step.WAIT;
            }
            sawEmpty = hand == HandState.EMPTY;
            return sawEmpty && now - deadline < 0 ? Step.WAIT : manual(hand);
        }
    }

    private static Request pending;

    private TotemRefill() {
    }

    public static void onActivation() {
        OffhandCoordinator.totemUsed();
        OneSwapConfig cfg = OneSwapConfig.get();
        if (cfg.autoRefill()) {
            pending = new Request(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ActionTiming.UTILITY.sampleMs(cfg)));
        }
    }

    public static void reset() {
        pending = null;
    }

    static boolean requested(MinecraftClient mc, boolean manual, boolean busy) {
        var cfg = OneSwapConfig.get();
        if (!cfg.autoRefill()) reset();
        boolean direct = cfg.enabled && manual && mc.currentScreen == null;
        if (pending == null && !direct) return false;
        ItemStack offhand = mc.player.getOffHandStack();
        HandState state = offhand.isEmpty() ? HandState.EMPTY : offhand.isOf(Items.TOTEM_OF_UNDYING)
                ? HandState.TOTEM : HandState.OTHER;
        if (direct && busy) {
            Overlay.error(mc, "oneswap.totem.busy");
            return false;
        }
        Step step = direct ? Request.manual(state) : pending.advance(System.nanoTime(), state, busy);
        if (step == Step.WAIT) return false;
        reset();
        if (step == Step.OCCUPIED) Overlay.error(mc, "oneswap.totem.occupied");
        if (step == Step.EXPIRED) Overlay.error(mc, "oneswap.totem.busy");
        return step == Step.REFILL;
    }

    static boolean pending() {
        return pending != null;
    }

    static void complete(MinecraftClient mc, OffhandState.Result result) {
        if (result == OffhandState.Result.READY) {
            Overlay.show(mc, Text.translatable("oneswap.totem.restored").formatted(Formatting.GREEN));
        } else {
            Overlay.error(mc, result == OffhandState.Result.MISSING ? "oneswap.totem.empty" : "oneswap.totem.busy");
        }
    }
}
