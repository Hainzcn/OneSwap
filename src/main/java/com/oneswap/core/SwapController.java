package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.LivingEntityAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.PiercingWeaponComponent;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.consume.UseAction;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
 *       {@code PlayerInteractEntity}）。这条分支在判断准星类型之前，所以单击前刺与
 *       「有没有打到实体」无关，对着空气也是完整的一次前刺 + 突进附魔结算。</li>
 *   <li><b>长矛的两条入口</b>：左键（{@code doAttack}）与右键（{@code doItemUse}）分工不同
 *       ——<b>右键是预备，左键是突进</b>。右键把剑/斧换成空手（{@link #armEmptyHand}），
 *       左键再按下去，此时手上真的是空手，{@code ATTACK_SPEED} 已经跨 tick 刷成 4.0，
 *       原版蓄力门禁自然只要求 5 tick；松开右键由 {@link #onClientTick} 换回原武器，
 *       中途穿上鞘翅则由 {@link #onElytraEquipped} 当场换回（那个组合下右键已经归烟花护航天下了）。</li>
 * </ul>
 *
 * <p>长矛看起来有两套攻击，但只有一套和我们有关：<b>单击</b>是前刺（立刻结算伤害与突进）；
 * <b>右键长按</b>是端枪蓄势（{@code doItemUse} → {@code kinetic_weapon}，靠冲刺速度结算）。
 * 端枪那条链我们没碰。</p>
 *
 * <p>「名单允许的手持物」由 {@link TriggerFilter} 决定：黑名单（默认排除矛/锤/剑/斧/镐/铲/锄/木棍）
 * 命中即跳过，白名单（默认只有空手）未命中即跳过。名单只管<b>不在预备状态时的左键</b>：
 * 手持剑/斧直接左键就是普通挥击；预备状态是我们自己切的空手，绕过名单。</p>
 *
 * <p>长矛的节奏由 {@link OneSwapConfig#spearResetLungeCooldown} 切换，左右键共用同一套：</p>
 * <ul>
 *   <li><b>开</b>：同一 tick 内换矛打完，节奏由 {@link OneSwapConfig#spearLungeIntervalMs} 自计时
 *       （0 = 不限），突进不消耗手上的蓄力——此时伤害取的是空手的 1.0。</li>
 *   <li><b>关</b>：原版口径，冷却就是原版那条蓄力条。预备状态下手上是空手，所以天然是
 *       5 tick 一发，冷却条真的会掉。</li>
 * </ul>
 * <p>两道门禁都排在<b>任何换槽之前</b>：冷却没到就直接吞掉点击，一格都不切。否则高频连点会让
 * 换槽连成一片，看起来像「一直在切矛」却一发都打不出去。</p>
 * <p>回切延迟也各自一套，重锤用 {@link OneSwapConfig#effectiveDelayMs()}，长矛用
 * {@link OneSwapConfig#spearEffectiveDelayMs()}。</p>
 *
 * <p>两条路径各自都有「快捷栏」和「背包」两种取武器方式：快捷栏里有就只改选中格
 * （{@link SlotSwitcher}，不动物品），没有则从主背包换上来（{@link InventorySwapper}，
 * 真实移动物品）。背包这种必须当场换回、不受抖动延迟影响——物品在快捷栏里多待一帧，
 * 被玩家手动整理或断线打断的概率就多一分。</p>
 *
 * <p>重锤这条还多一层选择：<b>要不要为了一把更好的锤去动背包</b>。
 * {@link OneSwapConfig#preferHotbarMace} 决定快捷栏那把是否无条件优先，两种情况都由
 * {@link WeaponScanner#findMaceForSwap} 统一收敛成一个索引，这里只管按索引走哪条路。</p>
 */
public final class SwapController {
    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");
    private static final SwapController INSTANCE = new SwapController();

    /** 重锤路径本次走的是哪条分支，决定 RETURN 阶段怎么还原。 */
    private enum MaceMode {
        NONE,
        /** 剑/斧 → 快捷栏里的锤。 */
        HOTBAR,
        /** 剑/斧 → 主背包里的锤（真实物品移动，必须立刻换回）。 */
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
    /**
     * 上一次突进的时刻（{@code System.nanoTime()}）。
     *
     * <p>突进自己的冷却用它算，<b>不用</b> {@code ticksSinceLastAttack}：那个计数是「手上这把武器」
     * 的蓄力，而突进用的是长矛，两者攻速不是一回事。</p>
     */
    private long lastLungeNanos;
    private boolean lungeFired;
    /**
     * 是否处于「右键预备」状态：主手已经被换成空手（或快捷栏里的中性物品），等玩家自己按左键。
     *
     * <p>这是右键的唯一职责。预备期间按住右键不放也不会重复触发——重复派发的
     * {@code doItemUse} 在 {@link #armEmptyHand} 开头被直接吞掉。</p>
     */
    private boolean armed;
    /** 原剑/斧所在的快捷栏格，松开右键时切回这里。 */
    private int armedOriginSlot = -1;
    /**
     * 预备期间占据的快捷栏格。
     *
     * <p>走「快捷栏换槽」时是另一格；走「暂存进背包」时就是原来的格（切走之后它变空了）。
     * 玩家在这期间自己换过槽（当前格不等于它）就认为预备作废，不硬把人拽回去。</p>
     */
    private int armedHoldSlot = -1;
    /** 原武器被暂存进背包的索引；-1 表示走的是快捷栏换槽，没有动过物品。 */
    private int armedStashIndex = -1;

    private SwapController() {
    }

    public static SwapController getInstance() {
        return INSTANCE;
    }

    // ═══════════════════════════════════════════════════════════════
    // 长矛：单击（左键或右键）→ 秒切前刺
    // ═══════════════════════════════════════════════════════════════

    /**
     * 处理一次点击。左右键分工完全不同：
     *
     * <ul>
     *   <li><b>右键</b>（{@code doItemUse}）：<b>预备</b>。把手上的剑/斧换成空手（或快捷栏里的
     *       中性物品），然后让玩家自己按左键。{@link #armed} 记录这次预备，松开右键时由
     *       {@link #onClientTick} 换回原武器。</li>
     *   <li><b>左键</b>（{@code doAttack}）：<b>突进</b>。蓄力门禁按<b>当前手持</b>算——预备状态下
     *       手上已经是空手，于是原版门禁自然读到 4.0（5 tick 满），不需要任何「同 tick 偷换手」。</li>
     * </ul>
     *
     * <p>这么做的关键是：<b>属性快照由玩家自己跨 tick 换出来</b>。{@code ATTACK_SPEED} 要到
     * tick 末尾的 {@code sendEquipmentChanges} 才按主手刷新，而「按下右键」这个动作本身就跨过了
     * 至少一个 tick，所以左键按下时读到的确实就是空手的 4.0。之前那些「同一 tick 内换矛再打」
     * 的做法拿不到这个快照，只能改用自计时绕开。</p>
     *
     * <p>代价是突进那一下的 {@code ATTACK_DAMAGE} 也是空手的 1.0。突进本来就是位移手段
     * （位移由附魔等级的 {@code apply_impulse} 决定，与伤害无关），所以只影响伤害。</p>
     *
     * <p>「这一下能不能打出去」由 {@link OneSwapConfig#spearResetLungeCooldown} 切换：</p>
     * <ul>
     *   <li><b>开启（绕过）</b>：{@link OneSwapConfig#spearLungeIntervalMs} 自计时，0 = 不限；
     *       打完把 {@code ticksSinceLastAttack} 还回去，突进不占用手上武器的蓄力。</li>
     *   <li><b>关闭（原始）</b>：原版 {@code isBelowMinimumAttackCharge}。预备状态下手上是空手，
     *       于是就是「空手 5 tick 一发」，冷却条真的会掉。</li>
     * </ul>
     *
     * <p>两道门禁都排在换矛之前：没到点就吞掉点击，一格都不切。</p>
     *
     * @param leftClick true = 左键（{@code doAttack}），false = 右键（{@code doItemUse}）
     * @return true 表示这一次点击已被我们接管，调用方应当取消原版方法
     */
    public boolean tryLunge(MinecraftClient mc, ClientPlayerEntity player, boolean leftClick) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.spearSwap) {
            return false;
        }
        if (!leftClick && !cfg.spearRightClick) {
            return false;
        }
        if (mc == null || player == null || mc.world == null || mc.interactionManager == null) {
            return false;
        }
        if (player.isRiding() || player.isSpectator() || player.isUsingItem()) {
            return false;
        }
        // 回切还挂着：上一发突进的长矛还没换回手上。重锤那条交还原版，长矛这条直接吞掉，
        // 等调度器按原定时间把武器换回来——冷却区间里不该有任何切换动作。
        if (ReturnScheduler.isPending()) {
            if (!ReturnScheduler.isPendingFor(ReturnScheduler.Owner.SPEAR)) {
                return false;
            }
            return true;
        }
        if (leftClick && mc.interactionManager.isBreakingBlock()) {
            return false;
        }
        if (mc.interactionManager.isFlyingLocked()) {
            return false;
        }
        HitResult crosshair = mc.crosshairTarget;
        if (crosshair == null) {
            return false;
        }

        PlayerInventory inventory = player.getInventory();
        int current = inventory.getSelectedSlot();
        if (current < 0 || current >= WeaponScanner.HOTBAR_SIZE) {
            return false;
        }

        if (!leftClick) {
            return armEmptyHand(mc, player, cfg, crosshair);
        }

        // ── 左键：突进 ───────────────────────────────────────────
        // 预备期间玩家自己滚轮/数字键换了槽：预备作废，按正常手持物处理。
        // 走 stash 路径时原武器还在背包里，必须借 disarm 换回来——只清标记会把它永久留在包里；
        // 走快捷栏路径则物品一件没动，直接清标记就行，别硬把玩家拽回原来的格。
        if (armed && current != armedHoldSlot) {
            if (armedStashIndex >= 0) {
                disarm(mc);
                current = inventory.getSelectedSlot();
                if (current < 0 || current >= WeaponScanner.HOTBAR_SIZE) {
                    return false;
                }
            } else {
                clearArmed();
            }
        }
        // 对着方块单击是挖 / 放 / 开箱，抢过来会让玩家没法用别的工具和方块
        if (crosshair.getType() == HitResult.Type.BLOCK) {
            return false;
        }

        ItemStack held = player.getMainHandStack();
        WeaponKind kind = WeaponScanner.kindOf(held);
        if (kind == WeaponKind.SPEAR) {
            // 手上已经是长矛：前刺本来就该由原版打出去
            return false;
        }

        if (!armed) {
            // 不在预备状态：照旧按名单判定。黑名单里的剑/斧命中即放行给原版，
            // 所以「手持剑斧左键」是普通挥击，不会变成突进。
            if (!TriggerFilter.allows(held)) {
                return false;
            }
            // 重锤优先：准星对实体 + 剑/斧 + 锤可用时，这一下应当留给重锤
            if (macePreempts(player, kind, crosshair)) {
                return false;
            }
        }

        // 找矛：先快捷栏，再主背包（两条路同序）
        int spearSlot = WeaponScanner.findSpearSlot(player, inventory);
        if (spearSlot == current) {
            spearSlot = -1;
        }
        int invIndex = -1;
        if (spearSlot < 0) {
            if (!cfg.inventorySpearSwap) {
                return false;
            }
            invIndex = WeaponScanner.findSpearInInventory(player, inventory);
            if (invIndex < 0) {
                return false;
            }
        }

        // 突进的节奏，两套系统由「突进冷却重置」切换。门禁排在<b>任何换槽之前</b>：
        // 没到点就直接吞掉这次点击，一格都不切——否则高频连点会让换槽包连成一片，
        // 看起来像「一直在切矛」，实际一发都没打出去。
        //
        //   reset = true  —— 同一 tick 内换矛就打完，门禁用 System.nanoTime 自计时（0 = 不限），
        //                    打完把 ticksSinceLastAttack 还回去，突进不占用手上武器的蓄力。
        //   reset = false —— 原版口径，冷却就是原版那条蓄力条。预备状态下手上是空手，
        //                    所以这里读到的就是 4.0（5 tick 满），冷却条真的会掉。
        boolean reset = cfg.spearResetLungeCooldown;
        ItemStack spearStack = inventory.getStack(spearSlot >= 0 ? spearSlot : invIndex);

        if (reset) {
            if (!lungeReady(cfg)) {
                return true;
            }
        } else if (player.isBelowMinimumAttackCharge(spearStack, 0)) {
            // 蓄力不足：原版走到这里也是什么都不发生，把点击吃掉即可
            return true;
        }
        return fireLunge(mc, player, cfg, current, spearSlot, invIndex, reset);
    }

    /**
     * 右键：把手上的剑/斧换成空手（或快捷栏里的中性物品），等玩家自己按左键。
     *
     * <p>为什么必须真的换手：{@code ATTACK_SPEED} 是实体属性，只在 tick 末尾按主手刷新。
     * 想让左键的蓄力门禁读到空手的 4.0，就必须让主手在那一刻<b>真的是空手</b>。
     * 而这个「换手 → 跨 tick」的过程由玩家按住右键的动作天然完成，不需要我们在同一个 tick 里
     * 玩任何时序把戏。</p>
     *
     * <p>换手目标按优先级找：</p>
     * <ol>
     *   <li>快捷栏里的空槽（最干净，不动任何物品）；</li>
     *   <li>快捷栏里的「中性物品」——既不是武器/工具，也没有使用动作（方块之类）。攻速同为空手的
     *       4.0、伤害同为 1.0，效果完全一样，但玩家不必腾出空槽；</li>
     *   <li>快捷栏占满时，把手上武器暂存进主背包的空格，当前格自然变空。</li>
     * </ol>
     *
     * @return true 表示这次右键已被接管（含「已经预备过」的重复派发）
     */
    private boolean armEmptyHand(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg,
                                 HitResult crosshair) {
        PlayerInventory inventory = player.getInventory();
        if (armed) {
            if (inventory.getSelectedSlot() == armedHoldSlot) {
                // 按住右键时原版每 tick 都会派发一次 doItemUse，这里全部吞掉，一次按住只预备一次
                return true;
            }
            // 玩家自己换了槽：预备作废，武器换回来，这次右键按普通右键处理
            disarm(mc);
        }
        // 准星对着方块：右键要留给开箱、按钮、门
        if (crosshair.getType() == HitResult.Type.BLOCK) {
            return false;
        }
        // 副手攥着盾牌/弓/食物/药水时，右键要留给它们
        ItemStack offhand = player.getOffHandStack();
        if (!offhand.isEmpty() && offhand.getUseAction() != UseAction.NONE) {
            return false;
        }
        WeaponKind kind = WeaponScanner.kindOf(player.getMainHandStack());
        if (kind != WeaponKind.SWORD && kind != WeaponKind.AXE) {
            return false;
        }

        int origin = inventory.getSelectedSlot();
        if (origin < 0 || origin >= WeaponScanner.HOTBAR_SIZE) {
            return false;
        }
        // 先确认真的有矛可用，否则预备完了也打不出去，白白换一趟手
        boolean haveSpear = WeaponScanner.findSpearSlot(player, inventory) >= 0
                || (cfg.inventorySpearSwap && WeaponScanner.findSpearInInventory(player, inventory) >= 0);
        if (!haveSpear) {
            return false;
        }

        int hold = WeaponScanner.findNeutralHotbarSlot(inventory, origin);
        if (hold >= 0 && SlotSwitcher.switchTo(mc, player, hold)) {
            armed = true;
            armedOriginSlot = origin;
            armedHoldSlot = hold;
            armedStashIndex = -1;
            return true;
        }

        int stash = WeaponScanner.findEmptyInventorySlot(inventory);
        if (stash >= 0 && InventorySwapper.swapWithHotbar(mc, player, stash, origin)) {
            armed = true;
            armedOriginSlot = origin;
            armedHoldSlot = origin;
            armedStashIndex = stash;
            return true;
        }

        // 背包也没有空格：跟背包里的中性物品交换（武器进背包，中性物到手上）。
        // 这一步以前缺了，所以「快捷栏塞满 + 背包没空格」时右键会毫无反应。
        int neutral = WeaponScanner.findNeutralInventorySlot(inventory);
        if (neutral >= 0 && InventorySwapper.swapWithHotbar(mc, player, neutral, origin)) {
            armed = true;
            armedOriginSlot = origin;
            armedHoldSlot = origin;
            armedStashIndex = neutral;
            return true;
        }
        return false;
    }

    /** 突进自己的冷却是否已过。 */
    private boolean lungeReady(OneSwapConfig cfg) {
        if (!lungeFired) {
            return true;
        }
        long intervalNanos = Math.max(0, cfg.spearLungeIntervalMs) * 1_000_000L;
        return System.nanoTime() - lastLungeNanos >= intervalNanos;
    }

    /**
     * 真正发一次前刺并挥手，可选地保管/还原 {@code ticksSinceLastAttack}。
     *
     * <p>原版这一步会把 {@code ticksSinceLastAttack} 归零，等于把突进记成一次「手上武器的挥击」，
     * 冷却条随即按手上武器的攻速重算。重置模式下突进是长矛的动作，不该占用手上武器的蓄力，
     * 所以打完之后还回去；原始模式下<b>故意不做</b>——冷却就该被消耗掉，由蓄力决定节奏。</p>
     */
    private boolean stabOnce(MinecraftClient mc, ClientPlayerEntity player,
                             PiercingWeaponComponent piercing, boolean reset) {
        if (piercing == null) {
            return false;
        }
        LivingEntityAccessor accessor = (LivingEntityAccessor) player;
        int savedTicks = reset ? accessor.oneswap$getTicksSinceLastAttack() : 0;
        mc.interactionManager.attackWithPiercingWeapon(piercing);
        player.swingHand(Hand.MAIN_HAND);
        if (reset) {
            accessor.oneswap$setTicksSinceLastAttack(savedTicks);
        }
        lungeFired = true;
        lastLungeNanos = System.nanoTime();
        return true;
    }

    /**
     * 真正打出一记前刺：换槽 → STAB → 换回。
     *
     * @param spearSlot 快捷栏里的矛；-1 表示走背包路径
     * @param invIndex  背包里的矛；只有 {@code spearSlot < 0} 时有意义
     * @param reset     true = 把突进从手上武器的蓄力里摘出去（存/还原 {@code ticksSinceLastAttack}）；
     *                  false = 让突进照原版消耗蓄力。冷却重置关闭时左右键都走 false
     */
    private boolean fireLunge(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg,
                              int current, int spearSlot, int invIndex, boolean reset) {
        PlayerInventory inventory = player.getInventory();
        // 背包路径要借一格空快捷栏当交换目标：矛落进空格，手上这把剑/斧就不会被挤进背包，
        // 「换回原武器」也就只是把选中格拨回去。没有空格时退化成「与当前格交换」。
        int prep = current;
        if (spearSlot < 0) {
            int empty = findEmptyHotbarSlot(inventory, current, -1);
            if (empty >= 0 && SlotSwitcher.switchTo(mc, player, empty)) {
                prep = empty;
            }
        }

        if (spearSlot >= 0) {
            if (!SlotSwitcher.switchTo(mc, player, spearSlot)) {
                restoreSelection(mc, player, current);
                return false;
            }
        } else if (!InventorySwapper.swapIntoSelectedSlot(mc, player, invIndex)) {
            restoreSelection(mc, player, current);
            return false;
        }

        PiercingWeaponComponent piercing = player.getMainHandStack().get(DataComponentTypes.PIERCING_WEAPON);
        if (piercing == null) {
            // 理论上不可能（刚按 tag 挑出来的矛）。真出了也别把物品留在半路
            if (invIndex >= 0) {
                InventorySwapper.swapWithHotbar(mc, player, invIndex, prep);
            }
            restoreSelection(mc, player, current);
            return false;
        }

        stabOnce(mc, player, piercing, reset);

        if (invIndex >= 0) {
            // 背包路径动过物品，必须当场换回，不能等抖动延迟
            InventorySwapper.swapWithHotbar(mc, player, invIndex, prep);
            SlotSwitcher.switchTo(mc, player, current);
            return true;
        }
        // 预备状态下切回的目标就是空手/中性物品格，没有任何「让矛多留一会儿」的必要：
        // 挥臂动画属于玩家而不是物品，切回去不影响它。强制 0 延迟还能避免回切挂起期间
        // 把下一次左键吞掉——按住右键连点就该一发接一发。
        int delay = armed ? 0 : cfg.spearEffectiveDelayMs();
        if (delay == 0) {
            SlotSwitcher.switchTo(mc, player, current);
        } else {
            ReturnScheduler.schedule(delay, spearSlot, current, ReturnScheduler.Owner.SPEAR);
        }
        return true;
    }

    /** 把选中格放回原处；已经在那一格上就什么都不做。 */
    private static void restoreSelection(MinecraftClient mc, ClientPlayerEntity player, int slot) {
        PlayerInventory inventory = player.getInventory();
        if (inventory.getSelectedSlot() != slot) {
            SlotSwitcher.switchTo(mc, player, slot);
        }
    }

    /**
     * 找一格可以「空手」的快捷栏槽位。
     *
     * <p>跳过当前格与被换出去的长矛格。按与当前格的距离取最近的一格：选中框只跳一格，
     * 视觉上最不突兀。</p>
     */
    private static int findEmptyHotbarSlot(PlayerInventory inventory, int current, int exclude) {
        int best = -1;
        int bestDistance = Integer.MAX_VALUE;
        for (int slot = 0; slot < WeaponScanner.HOTBAR_SIZE; slot++) {
            if (slot == current || slot == exclude) {
                continue;
            }
            if (!inventory.getStack(slot).isEmpty()) {
                continue;
            }
            int distance = Math.abs(slot - current);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = slot;
            }
        }
        return best;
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
        if (!(crosshair instanceof EntityHitResult hit)) {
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
        // 必须带上目标：选锤现在要看它的护甲与血量，两次调用（这里和 onPreAttack）看到的目标
        // 也必须是同一个，否则缓存会串味。
        return WeaponScanner.findMaceForSwap(player, inventory, cfg.preferHotbarMace, cfg.inventoryMaceSwap,
                hit.getEntity()) >= 0;
    }

    /**
     * 攻击开始时调用。返回 true 表示已经换过槽，RETURN 阶段需要还原。
     *
     * @param target 这一下要打的实体，用来读护甲与血量（只读，无副作用）；可以为 null
     */
    public boolean onPreAttack(MinecraftClient mc, ClientPlayerEntity player, Entity target) {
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

        boolean wantsSwap = (kind == WeaponKind.SWORD && cfg.swordToMace)
                || (kind == WeaponKind.AXE && cfg.axeToMace);
        if (!wantsSwap) {
            return false;
        }

        // 选锤：两种模式（优先快捷栏 / 全局择优）都在 WeaponScanner 里收敛成一个索引。
        // 0-8 = 快捷栏里的那把，只改选中格；9-35 = 主背包里的那把，要真实换上来。
        int pick = WeaponScanner.findMaceForSwap(player, inventory, cfg.preferHotbarMace,
                cfg.inventoryMaceSwap, target);
        if (pick < 0 || pick == current) {
            return false;
        }

        if (pick < WeaponScanner.HOTBAR_SIZE) {
            // 路径 1：快捷栏里就有锤，只改选中槽位，不动物品
            if (!SlotSwitcher.switchTo(mc, player, pick)) {
                return false;
            }
            maceMode = MaceMode.HOTBAR;
            maceReturnSlot = current;
            maceReturnKind = kind;
            macePending = true;
            maceSwapped = true;
            return true;
        }

        // 路径 2：锤在主背包里——用一次「与快捷栏交换」的点击把锤换上来
        if (InventorySwapper.swapIntoSelectedSlot(mc, player, pick)) {
            maceMode = MaceMode.INVENTORY;
            maceInventoryIndex = pick;
            maceReturnSlot = current;
            maceReturnKind = kind;
            macePending = true;
            maceSwapped = true;
            return true;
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
            ReturnScheduler.schedule(delay, player.getInventory().getSelectedSlot(), backTo,
                    ReturnScheduler.Owner.MACE);
        }
    }

    /**
     * 鞘翅上身之后的状态更新：<b>把主手交还给原来那把剑 / 斧</b>，右键随即归烟花护航。
     *
     * <p>由换装备那一侧在换完之后当场调用（见 {@code OneSwapClient#pollElytraKey}）。要修的是
     * 这么一串：</p>
     * <ol>
     *   <li>没穿鞘翅、身上带着矛，按住右键 → {@link #armEmptyHand} 把剑 / 斧换成空手，{@link #armed} 成立；</li>
     *   <li>右键一直按着，中途按 R 换上鞘翅。</li>
     * </ol>
     *
     * <p>这时「预备」的前提整段塌掉了：{@link GlideFirework#blocksSpearPrep} 只要看到
     * 「穿着鞘翅 + 手持剑 / 斧」就把右键从预备路径上摘走，可主手这会儿还停在我们换出去的那格
     * 空手 / 中性物品上——于是既打不出突进（右键不再派发到 {@link #tryLunge}），也切不出烟花
     * （护航认的是「手上剑 / 斧」）。玩家的观感就是「按了 R，主手一直空着，副手也没烟花」。</p>
     *
     * <p>所以鞘翅一落地就把预备收掉：原武器回主手，下一 tick 的右键自然走进护航，由它把副手
     * 换成烟花。这条更新必须由换装备那一侧<b>当 tick</b> 触发——{@link #onClientTick} 里那条兜底
     * 判定要晚一 tick 才看得到「已经穿着鞘翅」，白留一帧空手。</p>
     *
     * <p>脱鞘翅（R 的第二下）不会走到这里：穿鞘翅期间右键根本进不了预备，{@link #armed} 恒为假，
     * 而且方法自己还会再确认一次胸甲槽里确实是鞘翅。</p>
     */
    public void onElytraEquipped(MinecraftClient mc) {
        if (!armed) {
            // 没在预备状态：主手本来就不归我们管，一格都不用动
            return;
        }
        ClientPlayerEntity player = mc == null ? null : mc.player;
        if (player == null) {
            return;
        }
        // 只有鞘翅真的进了胸甲槽才收手：换失败、或者这次是把鞘翅脱下来，都不该动主手
        if (!player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA)) {
            return;
        }
        LOGGER.info("[OneSwap] Elytra equipped while the spear prep was armed; handing the main hand back");
        disarm(mc);
    }

    /**
     * 每个客户端 tick 末尾调一次：松开右键就把原武器换回来。
     *
     * <p>松开那一刻不会有 {@code doItemUse} 调用，所以「预备结束」只能在这里检测。放在 tick
     * 末尾（{@code END_CLIENT_TICK}）而不是输入处理里，是因为 {@code handleInputEvents} 早于它——
     * 同一 tick 内先派发（按下）、后检测（是否已松开），顺序正好，不会出现「刚按下就被判成松开」。</p>
     */
    public void onClientTick(MinecraftClient mc) {
        if (!armed || mc == null || mc.options == null) {
            return;
        }
        // 穿着鞘翅时「预备」整个不成立（见 GlideFirework#blocksSpearPrep）：主手必须交还给剑 / 斧，
        // 右键要留给副手那摞烟花。正常由 onElytraEquipped 在换装备的那一 tick 主动通知，这里兜住
        // 别的来路——自动穿甲、别的模组、服务端强制装备，别让主手一直空着
        if (mc.player != null && mc.player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA)) {
            LOGGER.info("[OneSwap] Elytra is worn while the spear prep is armed; handing the main hand back");
            disarm(mc);
            return;
        }
        if (mc.options.useKey.isPressed()) {
            return;
        }
        disarm(mc);
    }

    /**
     * 结束预备：把原武器换回手上。
     *
     * <p>先催熟挂起的回切，再换槽。否则「矛还留在手上」时直接切原武器，矛会被留在快捷栏里，
     * 而回切调度器还记着要把它换回去——两边打架。</p>
     */
    private void disarm(MinecraftClient mc) {
        if (!armed) {
            return;
        }
        ReturnScheduler.fireIfPending(mc);
        ClientPlayerEntity player = mc == null ? null : mc.player;
        if (player != null && mc.world != null) {
            PlayerInventory inventory = player.getInventory();
            if (armedStashIndex >= 0) {
                // 原武器还在背包里，必须换回来（不管玩家这期间有没有动过快捷栏）
                if (inventory.getSelectedSlot() != armedOriginSlot) {
                    SlotSwitcher.switchTo(mc, player, armedOriginSlot);
                }
                InventorySwapper.swapWithHotbar(mc, player, armedStashIndex, armedOriginSlot);
            } else if (inventory.getSelectedSlot() == armedHoldSlot) {
                // 玩家自己换成别的东西了，就别硬把他拽回去
                SlotSwitcher.switchTo(mc, player, armedOriginSlot);
            }
        }
        clearArmed();
    }

    private void clearArmed() {
        armed = false;
        armedOriginSlot = -1;
        armedHoldSlot = -1;
        armedStashIndex = -1;
    }

    /** 世界切换、断线、死亡时清空状态，避免把状态带到下一个场景。 */
    public void reset() {
        maceSwapped = false;
        maceMode = MaceMode.NONE;
        maceReturnSlot = -1;
        maceReturnKind = WeaponKind.OTHER;
        macePending = false;
        maceInventoryIndex = -1;
        lungeFired = false;
        clearArmed();
        WeaponScanner.invalidateMaceCache();
        ReturnScheduler.cancel();
    }
}
