package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.InventorySwapper.HotbarSwap;
import com.oneswap.mixin.LivingEntityAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.PiercingWeaponComponent;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.consume.UseAction;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** 分派攻击与右键，管理长矛预备期间借用的主手槽位。 */
public final class SwapController {
    private static final SwapController INSTANCE = new SwapController();

    private record SpearPrep(int origin, int heldSlot, HotbarSwap stash) {
    }

    private record MaceCandidate(ClientPlayerEntity player, Entity target, int slot, ItemStack stack) {
        boolean matches(ClientPlayerEntity player, Entity target) {
            return this.player == player && this.target == target
                    && ItemStack.areEqual(stack, player.getInventory().getStack(slot));
        }
    }

    private record MaceSwap(int origin, int selected, WeaponKind weapon, HotbarSwap stash) {
    }

    private ClientPlayerEntity activePlayer;
    private ClientWorld activeWorld;
    private SpearPrep spearPrep;
    private HotbarSwap pendingInventoryReturn;
    private MaceCandidate maceCandidate;
    private Long lastLungeNanos;

    private SwapController() {
    }

    public static SwapController getInstance() {
        return INSTANCE;
    }

    public boolean onAttackInput(MinecraftClient mc, BooleanSupplier vanilla) {
        updateContext(mc);
        MaceCandidate previous = maceCandidate;
        maceCandidate = null;
        try {
            return (mc.player == null || !tryLunge(mc, mc.player)) && vanilla.getAsBoolean();
        } finally {
            maceCandidate = previous;
        }
    }

    public boolean onUseInput(MinecraftClient mc) {
        updateContext(mc);
        ClientPlayerEntity player = mc.player;
        if (player == null || mc.world == null) {
            return false;
        }
        GlideFirework fireworks = GlideFirework.getInstance();
        if (fireworks.isFiring()) {
            return false;
        }
        boolean fireworkTakesPrecedence = GlideFirework.reservesUseKey(player);
        if (fireworkTakesPrecedence && spearPrep != null) {
            disarm(mc, player);
        }
        if (fireworkTakesPrecedence && WeaponScanner.kindOf(player.getMainHandStack()).isSwordOrAxe()) {
            return fireworks.onRightClick(mc, player);
        }

        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.spearRightClick || !canUseSpear(mc, player, cfg) || fireworkTakesPrecedence) {
            return false;
        }
        ReturnScheduler.Owner owner = ReturnScheduler.pendingOwner(player);
        return owner == null ? armEmptyHand(mc, player, cfg) : owner == ReturnScheduler.Owner.SPEAR;
    }

    private boolean canUseSpear(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg) {
        return cfg.enabled && cfg.spearSwap && mc.world != null && mc.interactionManager != null
                && mc.crosshairTarget != null && player.isAlive() && !player.isRiding()
                && !player.isSpectator() && !player.isUsingItem() && !mc.interactionManager.isFlyingLocked()
                && pendingInventoryReturn == null;
    }

    private boolean tryLunge(MinecraftClient mc, ClientPlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!canUseSpear(mc, player, cfg) || mc.interactionManager.isBreakingBlock()) {
            return false;
        }
        ReturnScheduler.Owner owner = ReturnScheduler.pendingOwner(player);
        if (owner != null) {
            return owner == ReturnScheduler.Owner.SPEAR;
        }

        PlayerInventory inventory = player.getInventory();
        int current = inventory.getSelectedSlot();
        if (spearPrep != null && current != spearPrep.heldSlot() && !disarm(mc, player)) {
            return false;
        }
        HitResult crosshair = mc.crosshairTarget;
        ItemStack held = player.getMainHandStack();
        WeaponKind kind = WeaponScanner.kindOf(held);
        if (crosshair.getType() == HitResult.Type.BLOCK || kind == WeaponKind.SPEAR) {
            return false;
        }
        if (spearPrep == null && (!TriggerFilter.allows(held) || macePreempts(player, kind, crosshair, cfg))) {
            return false;
        }

        int spear = WeaponScanner.findSpear(inventory, cfg.inventorySpearSwap);
        if (spear < 0) {
            return false;
        }
        boolean reset = cfg.spearResetLungeCooldown;
        if (reset ? !lungeReady(cfg) : player.isBelowMinimumAttackCharge(inventory.getStack(spear), 0)) {
            return true;
        }
        return fireLunge(mc, player, cfg, current, spear, reset);
    }

    private boolean armEmptyHand(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg) {
        PlayerInventory inventory = player.getInventory();
        int origin = inventory.getSelectedSlot();
        if (spearPrep != null) {
            if (origin == spearPrep.heldSlot()) {
                return true;
            }
            if (!disarm(mc, player)) {
                return false;
            }
        }
        if (mc.crosshairTarget.getType() == HitResult.Type.BLOCK
                || player.getOffHandStack().getUseAction() != UseAction.NONE
                || !WeaponScanner.kindOf(player.getMainHandStack()).isSwordOrAxe()
                || WeaponScanner.findSpear(inventory, cfg.inventorySpearSwap) < 0) {
            return false;
        }
        // 优先只改选中格，快捷栏无合适物品时才借用主背包。
        int hold = WeaponScanner.findNeutralHotbarSlot(inventory, origin);
        if (hold >= 0 && SlotSwitcher.switchTo(mc, player, hold)) {
            spearPrep = new SpearPrep(origin, hold, null);
            return true;
        }
        int stashSlot = WeaponScanner.findSpearPrepStorageSlot(inventory);
        HotbarSwap stash = stashSlot < 0 ? null
                : InventorySwapper.temporarilySwapHotbar(mc, player, stashSlot, origin);
        if (stash == null) {
            return false;
        }
        spearPrep = new SpearPrep(origin, origin, stash);
        return true;
    }

    private boolean lungeReady(OneSwapConfig cfg) {
        return lastLungeNanos == null || System.nanoTime() - lastLungeNanos
                >= TimeUnit.MILLISECONDS.toNanos(cfg.spearLungeIntervalMs);
    }

    private boolean fireLunge(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg,
                              int origin, int spear, boolean reset) {
        PlayerInventory inventory = player.getInventory();
        HotbarSwap stash = null;
        boolean fromHotbar = PlayerInventory.isValidHotbarIndex(spear);
        if (fromHotbar) {
            if (!SlotSwitcher.switchTo(mc, player, spear)) {
                return false;
            }
        } else {
            int empty = WeaponScanner.findEmptyHotbarSlot(inventory, origin);
            int prep = empty >= 0 && SlotSwitcher.switchTo(mc, player, empty) ? empty : origin;
            stash = InventorySwapper.temporarilySwapHotbar(mc, player, spear, prep);
            if (stash == null) {
                SlotSwitcher.switchTo(mc, player, origin);
                return false;
            }
        }

        PiercingWeaponComponent piercing = player.getMainHandStack().get(DataComponentTypes.PIERCING_WEAPON);
        boolean fired = false;
        try {
            if (piercing != null) {
                stabOnce(mc, player, piercing, reset);
                fired = true;
            }
            return fired;
        } finally {
            if (stash != null) {
                finishInventorySwap(mc, player, stash);
                SlotSwitcher.switchTo(mc, player, origin);
            } else {
                int delay = fired && spearPrep == null ? cfg.spearEffectiveDelayMs() : 0;
                returnSelection(mc, player, ReturnScheduler.Owner.SPEAR, spear, origin, delay);
            }
        }
    }

    private void stabOnce(MinecraftClient mc, ClientPlayerEntity player, PiercingWeaponComponent piercing,
                          boolean reset) {
        LivingEntityAccessor accessor = (LivingEntityAccessor) player;
        int savedTicks = reset ? accessor.oneswap$getTicksSinceLastAttack() : 0;
        try {
            mc.interactionManager.attackWithPiercingWeapon(piercing);
            lastLungeNanos = System.nanoTime();
            player.swingHand(Hand.MAIN_HAND);
        } finally {
            if (reset) {
                accessor.oneswap$setTicksSinceLastAttack(savedTicks);
            }
        }
    }

    private boolean macePreempts(ClientPlayerEntity player, WeaponKind kind, HitResult crosshair, OneSwapConfig cfg) {
        if (!(crosshair instanceof EntityHitResult hit) || !canUseMace(kind, cfg)) {
            return false;
        }
        Entity target = hit.getEntity();
        PlayerInventory inventory = player.getInventory();
        int slot = WeaponScanner.findMaceForSwap(player, inventory, cfg, target);
        if (slot < 0) {
            return false;
        }
        maceCandidate = new MaceCandidate(player, target, slot, inventory.getStack(slot).copy());
        return true;
    }

    private boolean canUseMace(WeaponKind kind, OneSwapConfig cfg) {
        return cfg.enabled && cfg.maceSwap && pendingInventoryReturn == null
                && ((kind == WeaponKind.SWORD && cfg.swordToMace) || (kind == WeaponKind.AXE && cfg.axeToMace));
    }

    /** 换位记录随本次 attackEntity 调用存活，攻击结束后立即或按配置回切。 */
    public void onEntityAttack(MinecraftClient mc, ClientPlayerEntity player, Entity target, Runnable vanilla) {
        updateContext(mc);
        OneSwapConfig cfg = OneSwapConfig.get();
        MaceSwap swap = beginMaceSwap(mc, player, target, cfg);
        try {
            vanilla.run();
        } finally {
            if (swap != null) {
                if (swap.stash() != null) {
                    finishInventorySwap(mc, player, swap.stash());
                } else if (swap.weapon() == WeaponKind.SWORD ? cfg.maceToSword : cfg.maceToAxe) {
                    returnSelection(mc, player, ReturnScheduler.Owner.MACE,
                            swap.selected(), swap.origin(), cfg.effectiveDelayMs());
                }
            }
        }
    }

    private MaceSwap beginMaceSwap(MinecraftClient mc, ClientPlayerEntity player, Entity target, OneSwapConfig cfg) {
        MaceCandidate candidate = maceCandidate;
        maceCandidate = null;
        WeaponKind kind = WeaponScanner.kindOf(player.getMainHandStack());
        if (mc.world == null || mc.interactionManager == null || !canUseMace(kind, cfg)
                || ReturnScheduler.pendingOwner(player) != null) {
            return null;
        }
        PlayerInventory inventory = player.getInventory();
        int origin = inventory.getSelectedSlot();
        int slot = candidate != null && candidate.matches(player, target) ? candidate.slot()
                : WeaponScanner.findMaceForSwap(player, inventory, cfg, target);
        if (slot < 0) {
            return null;
        }
        if (PlayerInventory.isValidHotbarIndex(slot)) {
            return SlotSwitcher.switchTo(mc, player, slot) ? new MaceSwap(origin, slot, kind, null) : null;
        }
        HotbarSwap stash = InventorySwapper.temporarilySwapHotbar(mc, player, slot, origin);
        return stash == null ? null : new MaceSwap(origin, origin, kind, stash);
    }

    private static void returnSelection(MinecraftClient mc, ClientPlayerEntity player, ReturnScheduler.Owner owner,
                                        int expected, int target, int delay) {
        if (player.getInventory().getSelectedSlot() != expected) {
            return;
        }
        if (delay == 0) {
            SlotSwitcher.switchTo(mc, player, target);
        } else {
            ReturnScheduler.schedule(player, owner, expected, target, delay);
        }
    }

    private void finishInventorySwap(MinecraftClient mc, ClientPlayerEntity player, HotbarSwap swap) {
        if (!swap.finish(mc, player)) {
            pendingInventoryReturn = swap;
        }
    }

    public void onElytraEquipped(MinecraftClient mc) {
        if (mc.player != null && GlideFirework.reservesUseKey(mc.player)) {
            disarm(mc, mc.player);
        }
    }

    public void onClientTick(MinecraftClient mc) {
        updateContext(mc);
        ClientPlayerEntity player = mc.player;
        if (player == null || mc.world == null) {
            return;
        }
        if (pendingInventoryReturn != null && pendingInventoryReturn.finish(mc, player)) {
            pendingInventoryReturn = null;
        }
        if (spearPrep == null) {
            return;
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.spearSwap || !cfg.spearRightClick || !player.isAlive()
                || !mc.options.useKey.isPressed() || GlideFirework.reservesUseKey(player)
                || player.getInventory().getSelectedSlot() != spearPrep.heldSlot()) {
            disarm(mc, player);
        }
    }

    private boolean disarm(MinecraftClient mc, ClientPlayerEntity player) {
        SpearPrep prep = spearPrep;
        if (prep == null) {
            return true;
        }
        if (pendingInventoryReturn != null) {
            return false;
        }
        if (prep.stash() != null) {
            if (!prep.stash().finish(mc, player)) {
                return false;
            }
        } else if (player.getInventory().getSelectedSlot() == prep.heldSlot()) {
            if (!SlotSwitcher.switchTo(mc, player, prep.origin())) {
                return false;
            }
        }
        spearPrep = null;
        return true;
    }

    private void updateContext(MinecraftClient mc) {
        if (mc.player != activePlayer || mc.world != activeWorld) {
            reset();
            activePlayer = mc.player;
            activeWorld = mc.world;
        }
    }

    public void reset() {
        activePlayer = null;
        activeWorld = null;
        spearPrep = null;
        pendingInventoryReturn = null;
        maceCandidate = null;
        lastLungeNanos = null;
        ReturnScheduler.cancel();
    }
}
