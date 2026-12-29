package com.oneswap.core;

import com.oneswap.config.ActionTiming;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.PlayerScreenHandler;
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
        OneSwapConfig cfg = OneSwapConfig.get();
        if (cfg.autoRefill()) {
            pending = new Request(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ActionTiming.UTILITY.sampleMs(cfg)));
        }
    }

    public static void reset() {
        pending = null;
    }

    public static void tick(MinecraftClient mc, boolean manual) {
        OneSwapConfig cfg = OneSwapConfig.get();
        ClientPlayerEntity player = mc.player;
        if (!cfg.enabled || player == null || mc.world == null || !player.isAlive() || player.isSpectator()) {
            reset();
            return;
        }
        if (!cfg.autoRefill()) {
            reset();
        }
        boolean direct = manual && mc.currentScreen == null;
        if (pending == null && !direct) {
            return;
        }
        ItemStack offhand = player.getOffHandStack();
        HandState state = offhand.isEmpty() ? HandState.EMPTY : offhand.isOf(Items.TOTEM_OF_UNDYING)
                ? HandState.TOTEM : HandState.OTHER;
        boolean busy = busy(mc, player);
        if (direct && busy) {
            Overlay.error(mc, "oneswap.totem.busy");
            return;
        }
        Step step = direct ? Request.manual(state) : pending.advance(System.nanoTime(), state, busy);
        if (step == Step.WAIT) {
            return;
        }
        reset();
        switch (step) {
            case REFILL -> refill(mc, player);
            case OCCUPIED -> Overlay.error(mc, "oneswap.totem.occupied");
            case EXPIRED -> Overlay.error(mc, "oneswap.totem.busy");
            default -> { }
        }
    }

    private static boolean busy(MinecraftClient mc, ClientPlayerEntity player) {
        return mc.interactionManager == null || mc.currentScreen != null || player.isUsingItem()
                || player.currentScreenHandler != player.playerScreenHandler
                || !player.playerScreenHandler.getCursorStack().isEmpty()
                || GlideFirework.getInstance().holdsOffhand() || SwapController.getInstance().holdsInventory()
                || ReturnScheduler.pending() || HotbarUse.usedThisTick(player);
    }

    private static void refill(MinecraftClient mc, ClientPlayerEntity player) {
        PlayerInventory inventory = player.getInventory();
        PlayerScreenHandler handler = player.playerScreenHandler;
        int index = findSpare(inventory);
        if (index < 0) {
            Overlay.error(mc, "oneswap.totem.empty");
            return;
        }
        int slot = SlotLookup.screenSlot(handler, inventory, index);
        if (player.getOffHandStack().isEmpty() && InventorySwapper.swapWithOffhand(mc, player, handler, slot)) {
            Overlay.show(mc, Text.translatable("oneswap.totem.restored").formatted(Formatting.GREEN));
        } else {
            Overlay.error(mc, "oneswap.totem.busy");
        }
    }

    private static int findSpare(PlayerInventory inventory) {
        int hotbar = -1;
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            if (index == inventory.getSelectedSlot() || !inventory.getStack(index).isOf(Items.TOTEM_OF_UNDYING)) {
                continue;
            }
            if (!PlayerInventory.isValidHotbarIndex(index)) {
                return index;
            }
            if (hotbar < 0) {
                hotbar = index;
            }
        }
        return hotbar;
    }
}
