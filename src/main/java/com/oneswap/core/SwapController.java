package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.util.hit.HitResult;

/**
 * 秒切的状态机。
 *
 * <p>两条路径的注入点完全不同，因为原版对它们的处理方式不同：</p>
 *
 * <ul>
 *   <li><b>重锤</b>：剑/斧 → 锤。注入 {@code ClientPlayerInteractionManager#attackEntity}
 *       的 HEAD/RETURN，攻击包由该方法自己发出，包序天然是「换槽 → 攻击」。</li>
 *   <li><b>长矛</b>：名单允许的手持物 → 长矛。长矛根本不走 attackEntity——{@code MinecraftClient#doAttack}
 *       一旦读到主手带 {@code piercing_weapon} 组件，就直接调用 {@code attackWithPiercingWeapon}
 *       然后 return，走的是一条完全独立的链路（发 {@code PlayerActionC2SPacket.STAB}，不是
 *       {@code PlayerInteractEntity}）。这条分支在判断准星类型之前，所以左键单击前刺与
 *       「有没有打到实体」无关，对着空气也是完整的一次前刺 + 突进附魔结算。</li>
 * </ul>
 *
 * <p>长矛看起来有两套攻击，但只有一套和我们有关：<b>左键单击</b>是前刺（{@code doAttack} →
 * {@code attackWithPiercingWeapon}，立刻结算伤害与突进）；<b>右键长按</b>是端枪蓄势
 * （{@code doItemUse} → {@code kinetic_weapon}，靠冲刺速度结算）。后者在 {@code doItemUse} 里，
 * 我们完全没碰，所以秒切只在单击时触发。</p>
 *
 * <p>「名单允许的手持物」由 {@link TriggerFilter} 决定：黑名单（默认排除矛/剑/斧/锤）命中即跳过，
 * 白名单（默认只有空手）未命中即跳过。两条路径的回切延迟各自独立：重锤用
 * {@link OneSwapConfig#effectiveDelayMs()}，长矛用 {@link OneSwapConfig#spearEffectiveDelayMs()}。</p>
 *
 * <p>两条路径各自都有「快捷栏」和「背包」两种取武器方式：快捷栏里有就只改选中格
 * （{@link SlotSwitcher}，不动物品），没有则从主背包换上来（{@link InventorySwapper}，
 * 真实移动物品）。背包这种必须当场换回、不受抖动延迟影响——物品在快捷栏里多待一帧，
 * 被玩家手动整理或断线打断的概率就多一分。</p>
 */
public final class SwapController {
    private static final SwapController INSTANCE = new SwapController();

    /** 长矛路径的「本次没有换槽」标记；回切槽位由 mixin 用局部状态保存，这里不留字段。 */
    public static final int NO_SWAP = -1;

    /** 重锤路径本次走的是哪条分支，决定 RETURN 阶段怎么还原。 */
    private enum MaceMode {
        NONE,
        /** 剑/斧 → 快捷栏里的锤。 */
        HOTBAR,
        /** 剑/斧 → 主背包里的锤（真实物品移动，必须立刻换回）。 */
        INVENTORY
    }

    /** 长矛路径本次走的是哪条分支，语义与 {@link MaceMode} 一一对应。 */
    private enum SpearMode {
        NONE,
        /** 手持物 → 快捷栏里的矛，只改选中格。 */
        HOTBAR,
        /** 手持物 → 主背包里的矛（真实物品移动，必须立刻换回）。 */
        INVENTORY
    }

    // ── 重锤路径状态 ─────────────────────────────────────────────
    private boolean maceSwapped;
    private MaceMode maceMode = MaceMode.NONE;
    private int maceReturnSlot = -1;
    private WeaponKind maceReturnKind = WeaponKind.OTHER;
    private boolean macePending;
    /** 被换进选中槽的那件背包物品的索引，用于原路换回。 */
    private int maceInventoryIndex = -1;

    // ── 长矛路径状态 ─────────────────────────────────────────────
    private SpearMode spearMode = SpearMode.NONE;
    /** 被换进快捷栏的那把矛在背包里的索引，换回时原样使用。 */
    private int spearInventoryIndex = -1;
    /**
     * 换出时占用的是哪一格快捷栏。
     *
     * <p>换回时用它而不是「当前选中格」：{@code SWAP} 点击按的是数字键序号，
     * 即便玩家在那一瞬滚了轮，也能把矛准确换回原来那一格。</p>
     */
    private int spearHotbarSlot = -1;

    private SwapController() {
    }

    public static SwapController getInstance() {
        return INSTANCE;
    }

    // ═══════════════════════════════════════════════════════════════
    // 长矛：左键单击前刺 → 秒切
    // ═══════════════════════════════════════════════════════════════

    /**
     * {@code MinecraftClient#doAttack} 的 HEAD。必须在读取主手的 piercing_weapon 组件之前换槽。
     *
     * <p>判定顺序刻意照抄原版 {@code doAttack} 的门禁：原版会先因 {@code attackCooldown}、
     * 骑乘、蓄力不足等原因 return false。这里先自己过一遍，只有确定这一下真的会打出去，
     * 才值得换槽——否则会出现「切成长矛 → 原版 return false → 再换回来」的一帧闪烁。</p>
     *
     * @return 换出去之前的槽位（回切目标），{@link #NO_SWAP} 表示本次没有换槽
     */
    public int onPreSpearAttack(MinecraftClient mc, ClientPlayerEntity player) {
        // 每次进入都清一遍：这一轮要么设成 HOTBAR/INVENTORY，要么保持 NONE
        spearMode = SpearMode.NONE;
        spearInventoryIndex = -1;
        spearHotbarSlot = -1;

        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.spearSwap) {
            return NO_SWAP;
        }
        if (mc == null || player == null || mc.world == null || mc.interactionManager == null) {
            return NO_SWAP;
        }
        // 上一次的回切还挂着：先让它落地，别在这里插一次换槽把它挤掉
        if (ReturnScheduler.isPending()) {
            return NO_SWAP;
        }

        // —— 以下是原版 doAttack 的前置门禁 ——
        if (mc.attackCooldown > 0) {
            return NO_SWAP;
        }
        if (player.isRiding()) {
            return NO_SWAP;
        }
        if (player.isSpectator()) {
            return NO_SWAP;
        }
        HitResult crosshair = mc.crosshairTarget;
        if (crosshair == null) {
            return NO_SWAP;
        }
        // 对着方块左键是挖方块，不是前刺。抢过来会让玩家没法用别的工具挖方块
        if (crosshair.getType() == HitResult.Type.BLOCK) {
            return NO_SWAP;
        }

        PlayerInventory inventory = player.getInventory();
        int current = inventory.getSelectedSlot();
        if (current < 0 || current >= WeaponScanner.HOTBAR_SIZE) {
            return NO_SWAP;
        }

        // 名单门禁。默认黑名单已经排除了矛、剑、斧、锤，所以手持这四类左键单击不会换成长矛；
        // 白名单模式下反过来，只有名单内的物品才触发（默认只有空手）。
        ItemStack held = player.getMainHandStack();
        if (!TriggerFilter.allows(held)) {
            return NO_SWAP;
        }
        WeaponKind kind = WeaponScanner.kindOf(held);

        // 手上已经是长矛：前刺本来就会发生，没有换的必要（也避免「手持 A 矛换 B 矛」这种意外）
        if (kind == WeaponKind.SPEAR) {
            return NO_SWAP;
        }

        // 这一次攻击本来就会交给重锤路径：让锤优先，否则下落中的剑/斧会被抢成前刺
        if (macePreempts(player, kind, crosshair)) {
            return NO_SWAP;
        }

        // 路径 1：快捷栏里就有矛，只改选中格，不动物品
        int spear = WeaponScanner.findSpearSlot(player, inventory);
        if (spear >= 0 && spear != current) {
            // 长矛要求满蓄力（minimum_attack_charge = 1.0），不满就打不出前刺。
            // 蓄力进度按「攻速属性」换算，而攻速属性要等下一次实体 tick 才会换成新武器那一套，
            // 所以这里用长矛那一格的组件、当前（旧武器）的攻速去算，和换过去之后 doAttack
            // 自己那一次判定完全等价——不满足就直接放弃，让这一下照常打在原来的武器上。
            if (player.isBelowMinimumAttackCharge(inventory.getStack(spear), 0)) {
                return NO_SWAP;
            }
            if (!SlotSwitcher.switchTo(mc, player, spear)) {
                return NO_SWAP;
            }
            spearMode = SpearMode.HOTBAR;
            return current;
        }

        // 路径 2：快捷栏没有矛，主背包里有——用一次「与快捷栏交换」把矛换上来。
        // 蓄力判定要先做：交换会真实移动物品，判定不过就别动，免得白换一趟还要再换回去。
        if (cfg.inventorySpearSwap) {
            int idx = WeaponScanner.findSpearInInventory(player, inventory);
            if (idx >= 0
                    && !player.isBelowMinimumAttackCharge(inventory.getStack(idx), 0)
                    && InventorySwapper.swapIntoSelectedSlot(mc, player, idx)) {
                spearMode = SpearMode.INVENTORY;
                spearInventoryIndex = idx;
                spearHotbarSlot = current;
                // 和快捷栏路径一样：换走手上的物品前先中断使用（拉弓/举盾/进食）
                SlotSwitcher.interruptUseIfNeeded(player);
                return current;
            }
        }
        return NO_SWAP;
    }

    /**
     * {@code MinecraftClient#doAttack} 的 RETURN。STAB 包已经发出。
     *
     * @param returnSlot {@link #onPreSpearAttack} 的返回值
     * @param attacked   {@code doAttack} 是否真的打出去了（true 等价于走了前刺分支）
     */
    public void onPostSpearAttack(MinecraftClient mc, ClientPlayerEntity player, int returnSlot, boolean attacked) {
        if (returnSlot == NO_SWAP || player == null) {
            return;
        }
        if (returnSlot < 0 || returnSlot >= WeaponScanner.HOTBAR_SIZE) {
            return;
        }

        SpearMode done = spearMode;
        int invIndex = spearInventoryIndex;
        int hotbarSlot = spearHotbarSlot;
        spearMode = SpearMode.NONE;
        spearInventoryIndex = -1;
        spearHotbarSlot = -1;

        // 路径 2 的还原：物品真的被挪过位置，必须当场换回去，不能等抖动延迟。
        // 矛在快捷栏里停留的每一帧都可能被玩家手动整理或断线打断，那就会永久错位。
        if (done == SpearMode.INVENTORY) {
            if (invIndex >= 0 && hotbarSlot >= 0) {
                InventorySwapper.swapWithHotbar(mc, player, invIndex, hotbarSlot);
            }
            return;
        }

        // 前刺没打出去（被原版别的门禁挡了）：立刻换回，别拖着
        if (!attacked) {
            SlotSwitcher.switchTo(mc, player, returnSlot);
            return;
        }

        int delay = OneSwapConfig.get().spearEffectiveDelayMs();
        if (delay == 0) {
            SlotSwitcher.switchTo(mc, player, returnSlot);
        } else {
            ReturnScheduler.schedule(delay, player.getInventory().getSelectedSlot(), returnSlot);
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 重锤：剑/斧 → 锤
    // ═══════════════════════════════════════════════════════════════

    /**
     * 这一次攻击会不会被重锤路径接走（只读判定，不产生任何副作用）。
     *
     * <p>长矛路径在 doAttack 的 HEAD，比重锤路径（attackEntity 内部）更早；而重锤只在
     * {@code attackEntity} 里才有机会，所以两者真会撞上的情形只有一种：准星对着实体、
     * 手上是剑/斧、且锤可用。这时必须让锤优先，否则下落中的剑会被抢成前刺，砸击没了。</p>
     *
     * <p>对着空气单击不可能走到 {@code attackEntity}，所以不算撞车，长矛照常秒切。</p>
     */
    private boolean macePreempts(ClientPlayerEntity player, WeaponKind kind, HitResult crosshair) {
        if (crosshair.getType() != HitResult.Type.ENTITY) {
            return false;
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        // 重锤秒切整体关掉时不抢占，这一下交给长矛路径
        if (!cfg.maceSwap) {
            return false;
        }
        boolean wants = (kind == WeaponKind.SWORD && cfg.swordToMace)
                || (kind == WeaponKind.AXE && cfg.axeToMace);
        if (!wants) {
            return false;
        }
        if (cfg.onlySwapWhenFalling && !WeaponScanner.isFalling(player)) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        if (WeaponScanner.findMaceSlot(player, inventory) >= 0) {
            return true;
        }
        return cfg.inventoryMaceSwap && WeaponScanner.findMaceInInventory(player, inventory) >= 0;
    }

    /**
     * 攻击开始时调用。返回 true 表示已经换过槽，RETURN 阶段需要还原。
     */
    public boolean onPreAttack(MinecraftClient mc, ClientPlayerEntity player) {
        maceSwapped = false;
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.maceSwap || player == null || mc == null || mc.world == null) {
            return false;
        }

        PlayerInventory inventory = player.getInventory();
        int current = inventory.getSelectedSlot();
        if (current < 0 || current >= WeaponScanner.HOTBAR_SIZE) {
            return false;
        }

        ItemStack held = player.getMainHandStack();

        // 触发门禁：重锤只有在下落达到阈值时才能打出暴击，站地面切锤没有意义。
        // 关闭该项后才允许在地面切锤（用破甲/密度打基础伤害）。
        if (cfg.onlySwapWhenFalling && !WeaponScanner.isFalling(player)) {
            return false;
        }

        WeaponKind kind = WeaponScanner.kindOf(held);

        // 已经切到锤子、等待回切的那一次攻击，不要再次触发
        if (kind == WeaponKind.MACE && macePending) {
            return false;
        }

        int target = -1;
        if (kind == WeaponKind.SWORD && cfg.swordToMace) {
            target = WeaponScanner.findMaceSlot(player, inventory);
        } else if (kind == WeaponKind.AXE && cfg.axeToMace) {
            target = WeaponScanner.findMaceSlot(player, inventory);
        }

        if (target >= 0 && target != current) {
            // 路径 1：快捷栏里就有锤，只改选中槽位，不动物品
            if (!SlotSwitcher.switchTo(mc, player, target)) {
                return false;
            }
            maceMode = MaceMode.HOTBAR;
            maceReturnSlot = current;
            maceReturnKind = kind;
            macePending = true;
            maceSwapped = true;
            return true;
        }

        // 路径 2：快捷栏没有锤，主背包里有锤——用一次「与快捷栏交换」的点击把锤换上来
        boolean wantsSwap = (kind == WeaponKind.SWORD && cfg.swordToMace)
                || (kind == WeaponKind.AXE && cfg.axeToMace);
        if (cfg.inventoryMaceSwap && wantsSwap) {
            int invIndex = WeaponScanner.findMaceInInventory(player, inventory);
            if (invIndex >= 0 && InventorySwapper.swapIntoSelectedSlot(mc, player, invIndex)) {
                maceMode = MaceMode.INVENTORY;
                maceInventoryIndex = invIndex;
                maceReturnSlot = current;
                maceReturnKind = kind;
                maceSwapped = true;
                return true;
            }
        }
        return false;
    }

    /**
     * 攻击结束时调用。此时攻击包已经发出，可以安全回切。
     */
    public void onPostAttack(MinecraftClient mc, ClientPlayerEntity player, boolean swapped) {
        if (!swapped || !maceSwapped) {
            maceSwapped = false;
            return;
        }
        maceSwapped = false;

        MaceMode done = maceMode;
        maceMode = MaceMode.NONE;

        // 路径 2 的还原：必须立刻换回去，不能等抖动延迟。
        // 物品被挪到背包里的时间越长，玩家中途手动整理背包或断线的风险越大。
        if (done == MaceMode.INVENTORY) {
            int idx = maceInventoryIndex;
            maceInventoryIndex = -1;
            maceReturnSlot = -1;
            maceReturnKind = WeaponKind.OTHER;
            macePending = false;
            if (player != null && idx >= 0) {
                InventorySwapper.swapIntoSelectedSlot(mc, player, idx);
            }
            return;
        }

        OneSwapConfig cfg = OneSwapConfig.get();
        int backTo = maceReturnSlot;
        WeaponKind kind = maceReturnKind;
        maceReturnSlot = -1;
        maceReturnKind = WeaponKind.OTHER;
        macePending = false;

        if (player == null || backTo < 0 || backTo >= WeaponScanner.HOTBAR_SIZE) {
            return;
        }

        if (done == MaceMode.HOTBAR) {
            boolean allowed = (kind == WeaponKind.SWORD && cfg.maceToSword)
                    || (kind == WeaponKind.AXE && cfg.maceToAxe)
                    || kind == WeaponKind.OTHER;
            if (!allowed) {
                // 配置为不回切：保持锤子在手
                return;
            }
        }

        int delay = cfg.effectiveDelayMs();
        if (delay == 0) {
            SlotSwitcher.switchTo(mc, player, backTo);
        } else {
            ReturnScheduler.schedule(delay, player.getInventory().getSelectedSlot(), backTo);
        }
    }

    /** 世界切换、断线、死亡时清空状态，避免把状态带到下一个场景。 */
    public void reset() {
        maceSwapped = false;
        maceMode = MaceMode.NONE;
        maceReturnSlot = -1;
        maceReturnKind = WeaponKind.OTHER;
        macePending = false;
        maceInventoryIndex = -1;
        spearMode = SpearMode.NONE;
        spearInventoryIndex = -1;
        spearHotbarSlot = -1;
        ReturnScheduler.cancel();
    }
}
