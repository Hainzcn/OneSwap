package com.oneswap.core;

import com.oneswap.config.ActionTiming;
import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.InventorySwapper.HotbarSwap;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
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

/** 分派攻击与右键，管理长矛预备期间借用的主手槽位。 */
public final class SwapController {
    private static final SwapController INSTANCE = new SwapController();

    /** 右键预备：主手空出的槽由 {@code hold} 占着，{@code stash} 非空表示借用了主背包。 */
    private record SpearPrep(int origin, int heldSlot, HotbarSwap stash) {
    }

    private final ShieldSlam slam = new ShieldSlam();
    private SpearPrep spearPrep;
    private HotbarSwap pendingInventoryReturn;
    private Long lastLungeNanos;

    private SwapController() {
    }

    public static SwapController getInstance() {
        return INSTANCE;
    }

    public MeleePlan prepareAttack(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || player == null || !player.isAlive() || player.isSpectator() || mc.world == null
                || mc.interactionManager == null || mc.currentScreen != null || pendingInventoryReturn != null) {
            return MeleePlan.VANILLA;
        }
        if (slam.pending()) {
            return MeleePlan.VANILLA;
        }
        ActionTiming owner = ReturnScheduler.beforeCombat(mc);
        if (owner != null) {
            return owner == ActionTiming.SPEAR ? MeleePlan.CONSUMED : MeleePlan.VANILLA;
        }
        var melee = meleePlan(mc, cfg);
        if (melee != null) return melee;
        if (spearPrep != null && player.getInventory().getSelectedSlot() != spearPrep.heldSlot()
                && !disarm(mc, player)) return MeleePlan.VANILLA;
        var plan = lungePlan(mc, cfg);
        if (plan == null) return MeleePlan.VANILLA;
        boolean handled = !plan.ready() || fireLunge(mc, player, player.getInventory().getSelectedSlot(), plan.slot());
        return handled ? MeleePlan.CONSUMED : MeleePlan.VANILLA;
    }

    /** 只读当前可执行的武器路径。队列交接、选槽和背包交换均留给实际攻击。 */
    ItemStack previewWeapon(MinecraftClient mc, Entity target, boolean assisted) {
        var player = mc.player;
        var held = player.getMainHandStack();
        if (mc.interactionManager == null || mc.interactionManager.isBreakingBlock() || holdsInventory()
                || ReturnScheduler.pending() || player.isRiding() || player.isUsingItem() || player.isUsingRiptide()
                || !assisted && mc.attackCooldown > 0
                || !held.isItemEnabled(mc.world.getEnabledFeatures()) || player.isBelowMinimumAttackCharge(held, 0)) {
            return ItemStack.EMPTY;
        }
        var cfg = OneSwapConfig.get();
        var plan = MeleePlan.choose(player, target, cfg);
        if (plan == null) return !assisted && lungePlan(mc, cfg) != null ? ItemStack.EMPTY : held;
        if (plan.action() != MeleePlan.Action.MACE || plan.origin() != player.getInventory().getSelectedSlot()
                || !PlayerInventory.isValidHotbarIndex(plan.slot())
                && !InventorySwapper.canSwapWithHotbar(mc, player, plan.slot(), plan.origin())) return ItemStack.EMPTY;
        return player.getInventory().getStack(plan.slot());
    }

    private static MeleePlan meleePlan(MinecraftClient mc, OneSwapConfig cfg) {
        return mc.crosshairTarget instanceof EntityHitResult hit ? MeleePlan.choose(mc.player, hit.getEntity(), cfg) : null;
    }

    /** 返回 true 表示本模组已接管这一下右键，调用方应取消原版 {@code doItemUse}。 */
    public boolean claimsUseInput(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        if (player == null || mc.world == null) {
            return false;
        }
        GlideFirework fireworks = GlideFirework.getInstance();
        if (fireworks.isFiring()) {
            return false;
        }
        ActionTiming owner = ReturnScheduler.beforeCombat(mc);
        boolean fireworkTakesPrecedence = GlideFirework.reservesUseKey(player);
        if (fireworkTakesPrecedence && spearPrep != null) {
            disarm(mc, player);
        }
        if (fireworkTakesPrecedence && WeaponScanner.kindOf(player.getMainHandStack()).isSwordOrAxe()) {
            return fireworks.onRightClick(mc, player);
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        if (fireworkTakesPrecedence || !cfg.spearRightClick || !canUseSpear(mc, player, cfg)) {
            return false;
        }
        return owner == null ? armEmptyHand(mc, player, cfg) : owner == ActionTiming.SPEAR;
    }

    private boolean canUseSpear(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg) {
        return cfg.enabled && cfg.spearSwap && mc.world != null && mc.interactionManager != null
                && mc.crosshairTarget != null && player.isAlive() && !player.isRiding()
                && !player.isSpectator() && !player.isUsingItem() && !mc.interactionManager.isFlyingLocked()
                && pendingInventoryReturn == null && !slam.pending();
    }

    private record Lunge(int slot, boolean ready) {}

    private Lunge lungePlan(MinecraftClient mc, OneSwapConfig cfg) {
        var player = mc.player;
        if (!canUseSpear(mc, player, cfg) || mc.interactionManager.isBreakingBlock()
                || mc.crosshairTarget.getType() == HitResult.Type.BLOCK) return null;
        ItemStack held = player.getMainHandStack();
        if (WeaponScanner.kindOf(held) == WeaponKind.SPEAR || spearPrep == null && !TriggerFilter.allows(held)) {
            return null;
        }
        PlayerInventory inventory = player.getInventory();
        int slot = WeaponScanner.findSpear(inventory, cfg.inventorySpearSwap);
        if (slot < 0) return null;
        var stack = inventory.getStack(slot);
        if (!stack.isItemEnabled(mc.world.getEnabledFeatures()) || !stack.contains(DataComponentTypes.PIERCING_WEAPON)) {
            return null;
        }
        boolean ready = cfg.resetLungeCharge() ? lungeReady(cfg) : !player.isBelowMinimumAttackCharge(stack, 0);
        return new Lunge(slot, ready);
    }

    private boolean lungeReady(OneSwapConfig cfg) {
        return lastLungeNanos == null || System.nanoTime() - lastLungeNanos
                >= TimeUnit.MILLISECONDS.toNanos(cfg.spearLungeIntervalMs);
    }

    private boolean fireLunge(MinecraftClient mc, ClientPlayerEntity player, int origin, int spear) {
        PlayerInventory inventory = player.getInventory();
        HotbarSwap stash = null;
        if (PlayerInventory.isValidHotbarIndex(spear)) {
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

        boolean fired = false;
        try {
            PiercingWeaponComponent piercing = player.getMainHandStack().get(DataComponentTypes.PIERCING_WEAPON);
            if (piercing != null) {
                CombatInteraction.stab(mc, player, piercing);
                lastLungeNanos = System.nanoTime();
                player.swingHand(Hand.MAIN_HAND);
                fired = true;
            }
            return fired;
        } finally {
            restoreAfterLunge(mc, player, stash, spear, origin, fired);
        }
    }

    /** 前刺用的长矛在手上只停留这一次调用；主背包借位必须立刻换回，快捷栏切换按配置延迟。 */
    private void restoreAfterLunge(MinecraftClient mc, ClientPlayerEntity player,
                                   HotbarSwap stash, int spear, int origin, boolean fired) {
        if (stash != null) {
            finishInventorySwap(mc, player, stash);
            SlotSwitcher.switchTo(mc, player, origin);
            return;
        }
        ActionTiming timing = fired && spearPrep == null ? ActionTiming.SPEAR : ActionTiming.IMMEDIATE;
        ReturnScheduler.restore(mc, timing, spear, origin);
    }

    void assistedClick(MinecraftClient mc, Entity target) {
        var player = mc.player;
        var held = player.getMainHandStack();
        if (!AimAssist.active(mc, OneSwapConfig.get()) || holdsInventory() || ReturnScheduler.beforeCombat(mc) != null
                || mc.interactionManager.isBreakingBlock() || !held.isItemEnabled(mc.world.getEnabledFeatures())
                || player.isBelowMinimumAttackCharge(held, 0)) return;
        var plan = MeleePlan.choose(player, target, OneSwapConfig.get());
        onEntityAttack(mc, target, plan, () -> mc.interactionManager.attackEntity(player, target));
        player.swingHand(Hand.MAIN_HAND);
    }

    public void onEntityAttack(MinecraftClient mc, Entity target, MeleePlan plan, Runnable vanilla) {
        ClientPlayerEntity player = mc.player;
        if (plan == null || plan.target() != target || player == null
                || player.getInventory().getSelectedSlot() != plan.origin()
                || WeaponScanner.kindOf(player.getMainHandStack()) != plan.source()) {
            vanilla.run();
            return;
        }
        if (!PlayerInventory.isValidHotbarIndex(plan.slot())) {
            HotbarSwap stash = InventorySwapper.temporarilySwapHotbar(mc, player, plan.slot(), plan.origin());
            try {
                vanilla.run();
            } finally {
                if (stash != null) {
                    finishInventorySwap(mc, player, stash);
                }
            }
            return;
        }
        if (plan.slot() != plan.origin() && !SlotSwitcher.switchTo(mc, player, plan.slot())) {
            vanilla.run();
            return;
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        try {
            vanilla.run();
        } catch (RuntimeException | Error failure) {
            ReturnScheduler.restore(mc, ActionTiming.IMMEDIATE, plan.slot(), plan.origin());
            throw failure;
        }
        if (player.getInventory().getSelectedSlot() != plan.slot()) {
            return;
        }
        if (plan.followUp() >= 0 && SlotSwitcher.switchTo(mc, player, plan.followUp())) {
            slam.start(mc, plan, cfg.stunSlamDelayTicks);
        } else if (plan.returnsToSource(cfg)) {
            ReturnScheduler.restore(mc, ActionTiming.MACE, plan.slot(), plan.origin());
        }
    }

    public void onStartTick(MinecraftClient mc) {
        slam.tick(mc);
    }

    private void finishInventorySwap(MinecraftClient mc, ClientPlayerEntity player, HotbarSwap swap) {
        if (!swap.finish(mc, player)) {
            pendingInventoryReturn = swap;
        }
    }

    boolean holdsInventory() {
        return pendingInventoryReturn != null || slam.pending() || spearPrep != null;
    }

    public void onElytraEquipped(MinecraftClient mc) {
        if (mc.player != null && GlideFirework.reservesUseKey(mc.player)) {
            disarm(mc, mc.player);
        }
    }

    public void onClientTick(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        if (player == null || mc.world == null) {
            return;
        }
        if (pendingInventoryReturn != null && pendingInventoryReturn.finish(mc, player)) {
            pendingInventoryReturn = null;
        }
        SpearPrep prep = spearPrep;
        if (prep == null) {
            return;
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        boolean prepStillValid = cfg.enabled && cfg.spearSwap && cfg.spearRightClick && player.isAlive()
                && mc.currentScreen == null && mc.options.useKey.isPressed() && !GlideFirework.reservesUseKey(player)
                && player.getInventory().getSelectedSlot() == prep.heldSlot();
        if (!prepStillValid) {
            disarm(mc, player);
        }
    }

    /** 收起右键预备。返回 false 表示这一下还不能收（背包换位未结算），调用方应让位给原版。 */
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

    /** 右键预备的前置：准星不在方块上、副手没有右键用途、主手是剑/斧、背包里有长矛。 */
    private boolean canArm(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg) {
        return mc.crosshairTarget.getType() != HitResult.Type.BLOCK
                && player.getOffHandStack().getUseAction() == UseAction.NONE
                && WeaponScanner.kindOf(player.getMainHandStack()).isSwordOrAxe()
                && WeaponScanner.findSpear(player.getInventory(), cfg.inventorySpearSwap) >= 0;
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
        if (!canArm(mc, player, cfg)) {
            return false;
        }
        // 优先只改选中格，快捷栏无合适物品时才借用主背包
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

    public void reset() {
        spearPrep = null;
        pendingInventoryReturn = null;
        slam.clear();
        lastLungeNanos = null;
        ReturnScheduler.cancel();
    }
}
