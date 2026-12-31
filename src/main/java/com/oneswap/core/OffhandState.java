package com.oneswap.core;

import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;

import java.util.function.IntPredicate;
import java.util.function.IntSupplier;

/** 一个副手最多持有一笔借用。只有两端均符合预期时才归还，纠正后同一请求不再点击。 */
final class OffhandState {
    enum Need {
        NONE, FIREWORK, SHIELD, TOTEM, REFILL;

        boolean matches(ItemStack stack) {
            return switch (this) {
                case NONE -> false;
                case FIREWORK -> stack.isOf(Items.FIREWORK_ROCKET);
                case SHIELD -> stack.isOf(Items.SHIELD) && stack.getDamage() < stack.getMaxDamage() - 1;
                case TOTEM, REFILL -> stack.isOf(Items.TOTEM_OF_UNDYING);
            };
        }
    }

    enum Result { READY, WAIT, MISSING, CHANGED }

    record Loan(Need owner, int source, ItemStack original, ItemStack expected) {
        boolean matches(PlayerInventory inventory) {
            if (!ItemStack.areEqual(original, inventory.getStack(source))) return false;
            ItemStack held = hand(inventory);
            if (ItemStack.areEqual(expected, held)) return true;
            if (owner != Need.SHIELD || !held.isOf(Items.SHIELD) || held.getDamage() < expected.getDamage()) return false;
            var unworn = held.copy();
            unworn.setDamage(expected.getDamage());
            return ItemStack.areEqual(expected, unworn);
        }
    }

    private Loan loan;
    private Loan settlement;
    private int remaining;
    private int consumeTicks;
    private int stable;
    private int manualPause;
    private Need waiting = Need.NONE;
    private Need rejected = Need.NONE;
    private long deadline;

    private static ItemStack hand(PlayerInventory inventory) {
        return inventory.getStack(PlayerInventory.OFF_HAND_SLOT);
    }

    Need owner() { return loan == null ? Need.NONE : loan.owner; }
    int reserved() { return loan == null ? -1 : loan.source; }
    boolean paused() { return manualPause > 0; }
    boolean settling() { return settlement != null; }

    void manual() {
        loan = settlement = null;
        waiting = rejected = Need.NONE;
        stable = remaining = consumeTicks = 0;
        manualPause = 10;
    }

    private Result abandon(Need requested) {
        rejected = requested == Need.NONE ? owner() : requested;
        loan = settlement = null;
        waiting = Need.NONE;
        stable = remaining = consumeTicks = 0;
        manualPause = 5;
        return Result.CHANGED;
    }

    // 1.21.11 烟花的扣减只在服务端发生，激活图腾的状态包也可能先于槽位同步。
    void consumed(Need item) {
        if (owner() == item) consumeTicks = 10;
    }

    private void observeConsumption(PlayerInventory inventory) {
        if (consumeTicks == 0 || loan == null) return;
        consumeTicks--;
        var held = hand(inventory);
        var expected = loan.expected;
        boolean removed = held.isEmpty() && expected.getCount() == 1;
        if (!removed && !(ItemStack.areItemsAndComponentsEqual(held, expected)
                && held.getCount() == expected.getCount() - 1)) return;
        if (!ItemStack.areEqual(loan.original, inventory.getStack(loan.source))) return;
        consumeTicks = 0;
        if (owner() == Need.TOTEM) {
            loan = settlement = null;
            remaining = 0;
        } else {
            loan = new Loan(loan.owner, loan.source, loan.original, held.copy());
            if (settlement != null) settlement = new Loan(Need.NONE, settlement.source, settlement.original, held.copy());
        }
    }

    static int spare(PlayerInventory inv, Need need, int reserved) {
        int hotbar = -1;
        for (int i = 0; i < PlayerInventory.MAIN_SIZE; i++) {
            if (i == inv.getSelectedSlot() || i == reserved || !need.matches(inv.getStack(i))) continue;
            if (!PlayerInventory.isValidHotbarIndex(i)) return i;
            if (hotbar < 0) hotbar = i;
        }
        return hotbar;
    }

    boolean available(PlayerInventory inventory, Need need) {
        return need.matches(hand(inventory)) || loan != null && need.matches(loan.original)
                || spare(inventory, need, reserved()) >= 0;
    }

    Result tick(PlayerInventory inventory, Need request, boolean busy, long now, IntSupplier delayMs,
                IntPredicate exchange) {
        if (manualPause > 0) manualPause--;
        if (rejected != request) rejected = Need.NONE;
        observeConsumption(inventory);
        if (settlement != null) {
            if (!settlement.matches(inventory)) return abandon(request);
            if (--remaining == 0) settlement = null;
        }
        if (loan != null && !loan.matches(inventory)) return abandon(request);
        if (request != waiting || busy) {
            waiting = busy ? Need.NONE : request;
            stable = 0;
            if (waiting == Need.SHIELD || waiting == Need.TOTEM) deadline = now + delayMs.getAsInt() * 1_000_000L;
        }
        if (busy || paused() || request != Need.NONE && rejected == request) return Result.WAIT;
        if (request == Need.REFILL && !hand(inventory).isEmpty()) return Result.CHANGED;
        if (request != Need.NONE && request.matches(hand(inventory))) {
            stable = 0;
            return Result.READY;
        }
        if (settlement != null) return Result.WAIT;
        if (request == Need.SHIELD && ++stable < 3) return Result.WAIT;
        if ((request == Need.TOTEM || request == Need.SHIELD) && now < deadline) return Result.WAIT;
        if (loan != null && request != owner()) {
            if (request != Need.NONE && !available(inventory, request)) return Result.MISSING;
            return restore(inventory, exchange) ? Result.WAIT : Result.CHANGED;
        }
        if (request == Need.NONE) return Result.READY;
        int source = spare(inventory, request, reserved());
        if (source < 0) return Result.MISSING;
        var original = hand(inventory).copy();
        var incoming = inventory.getStack(source).copy();
        if (!swap(inventory, source, original, incoming, exchange)) return abandon(request);
        if (request == Need.SHIELD) settlement = new Loan(request, source, original, incoming);
        if (request != Need.REFILL) {
            if (loan != null) {
                // 上一组烟花用尽后换入下一组，原副手仍在最初的借位槽。
                loan = new Loan(request, loan.source, loan.original, incoming);
            } else {
                loan = new Loan(request, source, original, incoming);
            }
        }
        return Result.READY;
    }

    boolean releaseFirework(PlayerInventory inventory, IntPredicate exchange) {
        if (owner() != Need.FIREWORK) return true;
        observeConsumption(inventory);
        return restore(inventory, exchange);
    }

    private boolean restore(PlayerInventory inventory, IntPredicate exchange) {
        if (loan.source == inventory.getSelectedSlot()) return false;
        if (!loan.matches(inventory)) {
            abandon(loan.owner);
            return false;
        }
        var current = hand(inventory).copy();
        if (!ItemStack.areEqual(current, loan.original)
                && !swap(inventory, loan.source, current, loan.original, exchange)) {
            abandon(loan.owner);
            return false;
        }
        loan = null;
        consumeTicks = 0;
        return true;
    }

    private boolean swap(PlayerInventory inventory, int source, ItemStack stored, ItemStack held, IntPredicate exchange) {
        if (!exchange.test(source)) return false;
        settlement = new Loan(Need.NONE, source, stored, held);
        remaining = 2;
        return settlement.matches(inventory);
    }
}
