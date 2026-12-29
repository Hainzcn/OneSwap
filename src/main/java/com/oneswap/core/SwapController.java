package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.InventorySwapper.HotbarSwap;
import com.oneswap.mixin.LivingEntityAccessor;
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
    /** 下一次 STAB 包要追加的 yaw 偏移；非 null 表示要改朝向，只活到这一下出网。 */
    private Float lungeYawOffset;
    private ClientPlayerEntity lungePlayer;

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
        ReturnScheduler.Owner owner = ReturnScheduler.pendingOwner(player);
        if (owner != null) {
            return owner == ReturnScheduler.Owner.SPEAR ? MeleePlan.CONSUMED : MeleePlan.VANILLA;
        }
        if (mc.crosshairTarget instanceof EntityHitResult hit) {
            MeleePlan melee = MeleePlan.choose(player, hit.getEntity(), cfg);
            if (melee != null) {
                return melee;
            }
        }
        return tryLunge(mc, player) ? MeleePlan.CONSUMED : MeleePlan.VANILLA;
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
        ReturnScheduler.Owner owner = ReturnScheduler.pendingOwner(player);
        return owner == null ? armEmptyHand(mc, player, cfg) : owner == ReturnScheduler.Owner.SPEAR;
    }

    private boolean canUseSpear(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg) {
        return cfg.enabled && cfg.spearSwap && mc.world != null && mc.interactionManager != null
                && mc.crosshairTarget != null && player.isAlive() && !player.isRiding()
                && !player.isSpectator() && !player.isUsingItem() && !mc.interactionManager.isFlyingLocked()
                && pendingInventoryReturn == null && !slam.pending();
    }

    private boolean tryLunge(MinecraftClient mc, ClientPlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!canUseSpear(mc, player, cfg) || mc.interactionManager.isBreakingBlock()) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        int current = inventory.getSelectedSlot();
        if (spearPrep != null && current != spearPrep.heldSlot() && !disarm(mc, player)) {
            return false;
        }
        HitResult crosshair = mc.crosshairTarget;
        ItemStack held = player.getMainHandStack();
        if (crosshair.getType() == HitResult.Type.BLOCK || WeaponScanner.kindOf(held) == WeaponKind.SPEAR) {
            return false;
        }
        if (spearPrep == null && !TriggerFilter.allows(held)) {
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
        // 八向突进：按 WASD 给出相对视角的方向，0 度即默认的视角朝向，不必改包。
        // 滑翔与水中本来就不吃突进冲量，改方向没有意义，直接跳过
        Float yawOffset = null;
        if (cfg.spearDirectionalLunge && !player.isGliding() && !player.isTouchingWater()) {
            float offset = LungeDirection.yawOffset(mc);
            if (offset != 0.0f) {
                yawOffset = offset;
            }
        }
        return fireLunge(mc, player, cfg, current, spear, reset, yawOffset);
    }

    private boolean lungeReady(OneSwapConfig cfg) {
        return lastLungeNanos == null || System.nanoTime() - lastLungeNanos
                >= TimeUnit.MILLISECONDS.toNanos(cfg.spearLungeIntervalMs);
    }

    private boolean fireLunge(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg,
                              int origin, int spear, boolean reset, Float yawOffset) {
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
                stabOnce(mc, player, piercing, reset, yawOffset);
                fired = true;
            }
            return fired;
        } finally {
            restoreAfterLunge(mc, player, cfg, stash, spear, origin, fired);
        }
    }

    /** 前刺用的长矛在手上只停留这一次调用；主背包借位必须立刻换回，快捷栏切换按配置延迟。 */
    private void restoreAfterLunge(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg,
                                   HotbarSwap stash, int spear, int origin, boolean fired) {
        if (stash != null) {
            finishInventorySwap(mc, player, stash);
            SlotSwitcher.switchTo(mc, player, origin);
            return;
        }
        int delay = fired && spearPrep == null ? cfg.spearEffectiveDelayMs() : 0;
        ReturnScheduler.restore(mc, ReturnScheduler.Owner.SPEAR, spear, origin, delay);
    }

    /** 突进是长矛的动作，不该占用手上剑/斧的蓄力，所以攻击前后把原版计时还回去。 */
    private void stabOnce(MinecraftClient mc, ClientPlayerEntity player, PiercingWeaponComponent piercing,
                          boolean reset, Float yawOffset) {
        LivingEntityAccessor accessor = (LivingEntityAccessor) player;
        int savedTicks = reset ? accessor.oneswap$getTicksSinceLastAttack() : -1;
        if (yawOffset != null) {
            lungeYawOffset = yawOffset;
            lungePlayer = player;
        }
        try {
            mc.interactionManager.attackWithPiercingWeapon(piercing);
            lastLungeNanos = System.nanoTime();
            player.swingHand(Hand.MAIN_HAND);
        } finally {
            // STAB 包已经出完，标记不能留到下一次攻击
            lungeYawOffset = null;
            lungePlayer = null;
            if (reset) {
                accessor.oneswap$setTicksSinceLastAttack(savedTicks);
            }
        }
    }

    /**
     * 供 mixin 调用：这一下 {@code STAB} 包要把服务端朝向偏转多少度（null = 照原样）。
     *
     * <p>取用即清，只对登记的玩家生效。偏移只覆盖 {@code yaw}：突进冲量取
     * {@code getRotationVector()}，同 tick 就能读到新值，所以不用等。</p>
     */
    public Float consumeLungeYawOffset(ClientPlayerEntity player) {
        Float pending = lungeYawOffset != null && player == lungePlayer ? lungeYawOffset : null;
        lungeYawOffset = null;
        lungePlayer = null;
        return pending;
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
            ReturnScheduler.restore(mc, ReturnScheduler.Owner.MACE, plan.slot(), plan.origin(), 0);
            throw failure;
        }
        if (player.getInventory().getSelectedSlot() != plan.slot()) {
            return;
        }
        if (plan.followUp() >= 0 && SlotSwitcher.switchTo(mc, player, plan.followUp())) {
            slam.start(mc, plan, cfg.stunSlamDelayTicks);
        } else if (plan.returnsToSource(cfg)) {
            ReturnScheduler.restore(mc, ReturnScheduler.Owner.MACE, plan.slot(), plan.origin(), cfg.effectiveDelayMs());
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
                && mc.options.useKey.isPressed() && !GlideFirework.reservesUseKey(player)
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
        lungeYawOffset = null;
        lungePlayer = null;
        ReturnScheduler.cancel();
    }
}
