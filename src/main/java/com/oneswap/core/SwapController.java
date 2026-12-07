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
import net.minecraft.entity.LivingEntity;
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

    /** 右键预备：主手空出的槽由 {@code hold} 占着，{@code stash} 非空表示借用了主背包。 */
    private record SpearPrep(int origin, int heldSlot, HotbarSwap stash) {
    }

    /** 本次输入内锁定的锤位，避免评分跑两遍。 */
    private record MaceCandidate(ClientPlayerEntity player, Entity target, int slot) {
        boolean matches(ClientPlayerEntity player, Entity target) {
            return this.player == player && this.target == target;
        }
    }

    private record MaceSwap(int origin, int selected, WeaponKind weapon, HotbarSwap stash) {
    }

    /**
     * 斧击已出手，锤在 {@code delay} 个客户端 tick 后补上。
     *
     * <p>{@code elapsed} 在 tick 末尾累加，因此 {@code delay} 为 1 时补锤落在下一个 tick，
     * 为 0 时与斧击同属一个 tick。{@code maceSlot} 是补锤时必须仍选中的槽位。</p>
     */
    private record PendingSlam(ClientPlayerEntity player, Entity target, int maceSlot, int origin,
                               int delay, int elapsed) {
    }

    private ClientPlayerEntity activePlayer;
    private ClientWorld activeWorld;
    private SpearPrep spearPrep;
    private HotbarSwap pendingInventoryReturn;
    private MaceCandidate maceCandidate;
    private PendingSlam pendingSlam;
    /** 补锤是从 tick 里发出的，会再次进入 {@link #onEntityAttack}；用它放行成原版攻击。 */
    private boolean slamRunning;
    private Long lastLungeNanos;
    /** 下一次 STAB 包要追加的 yaw 偏移；非 null 表示要改朝向，只活到这一下出网。 */
    private Float lungeYawOffset;
    private ClientPlayerEntity lungePlayer;

    private SwapController() {
    }

    public static SwapController getInstance() {
        return INSTANCE;
    }

    /** 返回值决定这一下左键是否继续交给原版。 */
    public boolean onAttackInput(MinecraftClient mc, BooleanSupplier vanilla) {
        updateContext(mc);
        try {
            return (mc.player == null || !tryLunge(mc, mc.player)) && vanilla.getAsBoolean();
        } finally {
            // 候选只在本次输入内有效；vanilla 没走到 attackEntity 时不能留给下一次
            maceCandidate = null;
        }
    }

    /** 返回值决定这一下右键是否继续交给原版。 */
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
        returnSelection(mc, player, ReturnScheduler.Owner.SPEAR, spear, origin, delay);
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

    private boolean macePreempts(ClientPlayerEntity player, WeaponKind kind, HitResult crosshair, OneSwapConfig cfg) {
        if (!(crosshair instanceof EntityHitResult hit) || !canUseMace(kind, cfg)) {
            return false;
        }
        Entity target = hit.getEntity();
        int slot = MaceEvaluator.findSlot(player, player.getInventory(), cfg, target);
        if (slot < 0) {
            return false;
        }
        maceCandidate = new MaceCandidate(player, target, slot);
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
        if (slamRunning) {
            vanilla.run();
            return;
        }
        // 举盾目标走破盾流程：换锤打在盾上没有任何收益，这一下的分派只能由这里决定
        if (isShielding(target) && isCombatHand(player) && cfg.enabled && cfg.shieldSlam
                && pendingSlam == null) {
            shieldSlam(mc, player, target, cfg, vanilla);
            return;
        }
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

    /**
     * 目标举盾时的一整段攻击：先以斧命中破盾，再按滞空条件补一记重锤。
     *
     * <p>契约：调用返回时，这一下点击已经恰好发出过一次攻击。斧击一定被盾挡下，它的唯一
     * 作用是禁用盾牌 5 秒；盾一旦被挡下，目标就进入受击后伤害免疫，补锤必须在同一个或紧接着
     * 的 tick 内把 smash 打进去，晚一点就会被免疫吃掉。</p>
     *
     * <p>斧与锤都只从快捷栏取：背包换位要动两格物品，一次攻击承担不起。没有斧时不做换锤——
     * 重锤没有破盾属性，换过去只会打在盾上。</p>
     */
    private void shieldSlam(MinecraftClient mc, ClientPlayerEntity player, Entity target,
                            OneSwapConfig cfg, Runnable vanilla) {
        PlayerInventory inventory = player.getInventory();
        int origin = inventory.getSelectedSlot();
        WeaponKind kind = WeaponScanner.kindOf(player.getMainHandStack());
        int axe = kind == WeaponKind.AXE ? origin : WeaponScanner.findAxe(inventory, origin);
        if (axe < 0) {
            vanilla.run();
            return;
        }
        // 补锤只在能砸出 smash 时做：斧击已经吃掉蓄力，平地那一下只剩零冷却的普攻
        int mace = -1;
        if (MaceEvaluator.canSmash(player, cfg)) {
            mace = kind == WeaponKind.MACE ? origin : WeaponScanner.findMace(inventory, origin);
        }
        if (axe != origin && !SlotSwitcher.switchTo(mc, player, axe)) {
            vanilla.run();
            return;
        }
        vanilla.run();
        if (mace < 0) {
            restoreAfterAxe(mc, player, origin, axe);
            return;
        }
        // 已经是锤时为空操作：手上那一把就是要补的锤
        SlotSwitcher.switchTo(mc, player, mace);
        if (cfg.stunSlamDelayTicks <= 0) {
            vanilla.run();
            returnSelection(mc, player, ReturnScheduler.Owner.MACE, mace, origin, cfg.effectiveDelayMs());
            return;
        }
        pendingSlam = new PendingSlam(player, target, mace, origin, cfg.stunSlamDelayTicks, 0);
    }

    /** 斧击之后回到原槽；原本就拿着斧时不动。 */
    private static void restoreAfterAxe(MinecraftClient mc, ClientPlayerEntity player, int origin, int axe) {
        if (axe != origin && player.getInventory().getSelectedSlot() == axe) {
            SlotSwitcher.switchTo(mc, player, origin);
        }
    }

    /**
     * 推进待补的那一锤。目标已消失、已够不着，或玩家自己换了槽，这一锤就作废。
     *
     * <p>{@code elapsed} 先加后比：{@code delay} 为 1 时，攻击那一 tick 末尾只累加一次，
     * 补锤落在下一个 tick 末尾；为 0 时当场出手。</p>
     */
    private void tickSlam(MinecraftClient mc, ClientPlayerEntity player) {
        PendingSlam slam = pendingSlam;
        if (slam.player() != player) {
            pendingSlam = null;
            return;
        }
        // 玩家自己换了槽就不再插手，槽位归他
        if (player.getInventory().getSelectedSlot() != slam.maceSlot()) {
            pendingSlam = null;
            return;
        }
        Entity target = slam.target();
        OneSwapConfig cfg = OneSwapConfig.get();
        if (mc.interactionManager == null || !target.isAlive() || target.isRemoved()
                || !player.canInteractWithEntity(target, 0.0)) {
            pendingSlam = null;
            returnSelection(mc, player, ReturnScheduler.Owner.MACE, slam.maceSlot(), slam.origin(),
                    cfg.effectiveDelayMs());
            return;
        }
        int elapsed = slam.elapsed() + 1;
        if (elapsed <= slam.delay()) {
            pendingSlam = new PendingSlam(slam.player(), target, slam.maceSlot(), slam.origin(),
                    slam.delay(), elapsed);
            return;
        }
        pendingSlam = null;
        slamRunning = true;
        try {
            mc.interactionManager.attackEntity(player, target);
        } finally {
            slamRunning = false;
        }
        returnSelection(mc, player, ReturnScheduler.Owner.MACE, slam.maceSlot(), slam.origin(),
                cfg.effectiveDelayMs());
    }

    /** 举盾判定只看原版状态：挡下攻击的未必是盾牌，但只有格挡中的目标才会禁用盾牌。 */
    private static boolean isShielding(Entity target) {
        return target instanceof LivingEntity living && living.isBlocking();
    }

    /** 只有手里拿着武器才接管这一下：空手、工具与长矛的左键不该被换成斧。 */
    private static boolean isCombatHand(ClientPlayerEntity player) {
        WeaponKind kind = WeaponScanner.kindOf(player.getMainHandStack());
        return kind.isSwordOrAxe() || kind == WeaponKind.MACE;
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
                : MaceEvaluator.findSlot(player, inventory, cfg, target);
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
        if (pendingSlam != null) {
            tickSlam(mc, player);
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
        pendingSlam = null;
        slamRunning = false;
        lastLungeNanos = null;
        lungeYawOffset = null;
        lungePlayer = null;
        ReturnScheduler.cancel();
    }
}
