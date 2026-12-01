package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.MinecraftClientAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.FireworksComponent;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 滑翔烟花：两段式，起跳助推（{@link #isBoosting()}）+ 滑翔护航（{@link #isArmed()}）。
 *
 * <p>为什么要它：滑翔时手动连点右键，原版每 4 tick 就放一发（约 5 发/秒），一摞烟花几秒就没；
 * 而烟花给的推力本来是按飞行时间算的（1 级 ≈ 1 秒），一秒一发才是刚好接上的节奏。这里就按
 * {@code 飞行时间 × 1 秒} 的间隔续发，飞行时间 1/2/3 分别对应 1/2/3 秒。</p>
 *
 * <h2>两段式</h2>
 * <ul>
 *   <li><b>起跳助推</b>：还没滑翔时（站在地面、正在上升、<b>或者正在下落</b>）一旦起手——
 *       长按 R，或穿着鞘翅时右键剑/斧——先把副手换成烟花，然后<b>持续右键使用</b>
 *       （每 4 tick 一次，和原版长按右键同节奏）。非滑翔时原版烟花本来就不消耗，这一段的
 *       全部意义就是「起跳的那一刻已经在按右键了」。</li>
 *   <li><b>滑翔护航</b>：一旦 {@code isGliding()} 成立并真的打出去一发，立刻停掉持续使用，
 *       转成<b>按飞行时间续发</b>的护航；起手那一下还按着就由它继续托管（R 或右键各自维持）。</li>
 * </ul>
 *
 * <h2>谁归护航管</h2>
 * <p><b>穿着鞘翅时，手持剑/斧的右键全部归这里</b>，不分滑翔与否——「右键预备突进」那个把武器
 * 换成空手的动作在穿鞘翅期间整个禁用，否则右手一空，副手那摞烟花这次右键就永远用不上。
 * 手里没有剑/斧、或背包里连一发烟花都没有时一律不接管，原版照常处理（放方块、开箱子…）。</p>
 *
 * <h2>三条关键设计</h2>
 * <ul>
 *   <li><b>副手是临时借的</b>：进入状态时把副手与背包里那摞烟花<b>对调</b>，退出时再对调回来。
 *       对调用的是 {@code SlotActionType.SWAP} + {@code button = 40}，也就是玩家对着那一格按
 *       <b>F 键换手</b>——一次点击、只取决于这两格，中间不经过光标（见
 *       {@link InventorySwapper#swapWithOffhand}）。盾牌、图腾这类副手常客因此在护航期间让位，
 *       松开按键就回到手上，物品一件都不会少。<b>副手原本是空的也照常还</b>——那一步的目标就是
 *       「让副手重新空出来」，见 {@link #restore}。</li>
 *   <li><b>护航的发射走原版 {@code doItemUse}</b>：主手那把剑/斧没有使用动作，原版自己就会落到
 *       副手，于是「主手剑 + 副手烟花」这一次右键与玩家手动右键完全等价。用 {@code @Invoker}
 *       调私有方法，不自己拼 {@code interactItem} 包——序列号、挥手动画、与方块/实体交互的先后
 *       顺序全都交给原版。起跳助推那一段则直接 {@code interactItem(OFF_HAND)}：地面上主手可能是
 *       食物或方块，走整套 {@code doItemUse} 会把它们吃掉/放下，只点副手才符合「就按一下右键」。</li>
 *   <li><b>原版的连发要压住</b>：按住右键时原版每 4 tick 又要一次，所以护航期间把
 *       {@code doItemUse} 整个取消掉，只在我们的计时点放行一次。这一条正是「右键由护航接管」，
 *       顺带也就把「右键预备突进」挡在外面了（见 {@link #blocksSpearPrep}）。代价是穿鞘翅、
 *       手持剑/斧时右键不再触发方块/实体交互——剑斧本来也没有右键用途，少这一下不碍事。</li>
 * </ul>
 *
 * <p>取烟花时故意跳过<b>当前选中的快捷栏格</b>：那一格是主手，对调之后主手的剑会变成副手原来
 * 的东西（盾牌之类），护航条件当场不成立，一切又要退回去，白白折腾一趟。</p>
 */
public final class GlideFirework {
    private static final GlideFirework INSTANCE = new GlideFirework();

    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    /** 长按判定：按满 8 tick（约 0.4 秒）才算「长按 R」，免得每次换鞘翅都顺带动副手。 */
    private static final int BOOST_HOLD_TICKS = 8;
    /** 助推阶段持续右键的节奏，与 {@code MinecraftClient#itemUseCooldown} 的 4 tick 对齐。 */
    private static final int USE_INTERVAL_TICKS = 4;
    /** 助推最多等这么久（10 秒）还没滑翔就收手，避免一直占着副手。 */
    private static final int BOOST_TIMEOUT_TICKS = 200;
    /** 归还失败最多重试这么多 tick，超了只记日志并放手（物品留在背包里，不会丢）。 */
    private static final int RESTORE_MAX_ATTEMPTS = 40;
    /**
     * 背包满、没地方放那摞烟花时最多等这么久（30 秒）。
     *
     * <p>不是「失败」，所以不计入 {@link #RESTORE_MAX_ATTEMPTS}；但也不能无限等——记录一直挂着，
     * 下一次起手（{@link #arm}）就永远进不来，整个护航看着就像坏了。</p>
     */
    private static final int RESTORE_WAIT_TICKS = 600;
    /**
     * 归还点击发出后，等几个 tick 再确认结果。
     *
     * <p>1.21 的点击包带 {@code revision} 和每个槽位的哈希；服务端发现自己的 revision 与包里的
     * 对不上，会先照常执行这次点击，然后把整份背包 {@code updateToClient()} 重发一遍——客户端
     * 刚才那份「已经换好了」的乐观结果被原地覆盖。所以「点了」不等于「成了」，隔几个 tick 回看一次。</p>
     */
    private static final int CONFIRM_TICKS = 4;

    /** 护航由谁维持：右键、鞘翅键（R），或没有护航。 */
    public enum Trigger {
        NONE, USE_KEY, ELYTRA_KEY
    }

    /** 起跳助推中：副手已是烟花，正持续右键等玩家滑翔。 */
    private boolean boosting;
    /** 助推由谁起手：右键或 R。首发成功后仍由它决定要不要接着托管。 */
    private Trigger boostTrigger = Trigger.NONE;
    /** 助推已经持续了多少 tick。 */
    private int boostTicks;
    /** 下一次「持续右键」还有几 tick。 */
    private int useCooldown;
    /** 助推转入滑翔后，第一发失败时的重试间隔。 */
    private int glideRetryCooldown;

    /** 护航是否进行中。 */
    private boolean armed;
    /** 本次按下 R 是否已经用掉了助推机会（松手才能再来一次）。 */
    private boolean boostConsumed;
    /**
     * 我们正在调用 {@code doItemUse} 的重入标记。
     *
     * <p>那一次调用必须原样放行给原版：既不能被「接管右键」取消，也不能落到
     * {@link SwapController#tryLunge} 手里——否则护航自己的发射会被换成空手，一发都打不出去。</p>
     */
    private boolean firing;

    /** 护航靠哪个键维持。 */
    private Trigger trigger = Trigger.NONE;

    /** 原副手物品被暂存到哪个 {@link PlayerInventory} 索引；-1 表示副手原本就是烟花。 */
    private int stashIndex = -1;
    /** 暂存的是什么东西，收尾时用来确认那一格没被玩家动过；null 表示原本副手是空的。 */
    private Item stashedItem;
    /** 归还尝试了多少次，失败重试用。 */
    private int restoreAttempts;
    /** 背包满、暂时无处可放时已经等了多少 tick。 */
    private int restoreWaitTicks;
    /** 归还点击已发出、还在等服务端确认的剩余 tick；0 表示没在等。 */
    private int confirmTicks;

    /** 下一次发射的时刻（{@code System.nanoTime()}）；0 表示「立刻」。 */
    private long nextFireNanos;

    /** 鞘翅键（R）这一 tick 是否按着，由 {@code OneSwapClient} 每 tick 喂进来。 */
    private boolean elytraHeld;
    /** R 已经连续按了多少 tick。 */
    private int elytraHeldTicks;

    private GlideFirework() {
    }

    public static GlideFirework getInstance() {
        return INSTANCE;
    }

    public boolean isArmed() {
        return armed;
    }

    public boolean isBoosting() {
        return boosting;
    }

    // ═══════════════════════════════════════════════════════════════
    // 外部输入：鞘翅键、右键
    // ═══════════════════════════════════════════════════════════════

    /**
     * 每 tick 由 {@code OneSwapClient} 喂一次 R 键状态。
     *
     * <p>长按判定只认「按下后连续按住的 tick 数」，与 {@code wasPressed()} 无关——GLFW 会把按住
     * 的键当重复事件反复送，靠它数不清。松手时同时把 {@link #boostConsumed} 复位，这样一次按下
     * 最多只能助推一次。</p>
     */
    public void setElytraHeld(boolean held) {
        if (held) {
            if (!elytraHeld) {
                elytraHeldTicks = 0;
                boostConsumed = false;
            }
            if (elytraHeldTicks < Integer.MAX_VALUE) {
                elytraHeldTicks++;
            }
        } else {
            elytraHeldTicks = 0;
            boostConsumed = false;
        }
        elytraHeld = held;
    }

    /**
     * 这个状态下右键是否<b>不</b>归「预备突进（换空手）」管。
     *
     * <p>判定只看「穿着鞘翅 + 手持剑/斧」，<b>不要求正在滑翔</b>：右手一旦被换成空手，副手这次
     * 右键就永远用不上了，烟花也就发不出去。所以只要穿着鞘翅，右键预备突进就整个禁用；注入点
     * 看到这里为 true 时会跳过 {@link SwapController#tryLunge}。</p>
     */
    public boolean blocksSpearPrep(MinecraftClient mc, ClientPlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        // 两个开关任开一个都不能让主手在穿鞘翅时变空手：护航和起跳助推都要靠副手那一发
        if (!cfg.enabled || (!cfg.glideFirework && !cfg.glideBoost)) {
            return false;
        }
        if (mc == null || player == null || mc.world == null) {
            return false;
        }
        if (!player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA)) {
            return false;
        }
        WeaponKind kind = WeaponScanner.kindOf(player.getMainHandStack());
        return kind == WeaponKind.SWORD || kind == WeaponKind.AXE;
    }

    /**
     * 我们是否正处在「自己发的那一发」的 {@code doItemUse} 调用里。
     *
     * <p>注入点看到它为 true 就必须原样放行：既不能取消（那这一发就没了），也不能落到
     * {@link SwapController#tryLunge} 手里（那会把主手换成空手，同样发不出去）。</p>
     */
    public boolean isFiring() {
        return firing;
    }

    /**
     * 右键按下时问一次：这次右键要不要由护航接管（调用方据此取消原版 {@code doItemUse}）。
     *
     * <p>返回 false 的情形都会原样交还原版：自己正在发射、状态不成立（没穿鞘翅 / 手上不是剑斧）、
     * 以及背包里根本没有烟花——最后这种如果也吞掉右键，玩家在箱子前点一下就成了「没反应」，
     * 不如让原版照常处理。</p>
     *
     * <p>接管后分两条路：已经在滑翔就直接进护航；还没滑翔（站着、跳起、下落中）先走
     * {@link #startBoost 起跳助推}——持续按着右键直到真发出一发，再转成护航。</p>
     */
    public boolean onRightClick(MinecraftClient mc, ClientPlayerEntity player) {
        if (firing) {
            return false;
        }
        if (!blocksSpearPrep(mc, player)) {
            return false;
        }
        if (armed || boosting) {
            // 已经有一轮在跑：只负责「别让原版自己再发一发」，维持键不改——否则一次误触右键
            // 就会把 R 那边的托管抢过来，松手时连它一起收掉
            return true;
        }
        if (!hasFirework(player)) {
            return false;
        }
        if (player.isGliding()) {
            return arm(mc, player, Trigger.USE_KEY);
        }
        startBoost(mc, player, Trigger.USE_KEY);
        return boosting;
    }

    // ═══════════════════════════════════════════════════════════════
    // 每 tick：助推 → 护航 → 收尾
    // ═══════════════════════════════════════════════════════════════

    /**
     * 每个客户端 tick 末尾调一次。
     *
     * <p>顺序是固定的：先看助推（它优先级最高，滑翔第一发就在这一步打出去），再看待续发的
     * 护航，最后才轮到收尾。收尾失败（比如玩家正开着背包）会在下一 tick 继续试，物品只是多留在
     * 背包格几秒，不会丢。</p>
     */
    public void onClientTick(MinecraftClient mc) {
        ClientPlayerEntity player = mc == null ? null : mc.player;
        if (player == null || mc.world == null) {
            reset();
            return;
        }

        if (boosting) {
            tickBoost(mc, player);
            return;
        }

        if (!armed && canStartByElytraKey(mc, player)) {
            // 已经在滑翔（比如换了趟鞘翅又飞起来）：直接进护航；否则先起跳助推
            if (player.isGliding()) {
                arm(mc, player, Trigger.ELYTRA_KEY);
            } else {
                startBoost(mc, player, Trigger.ELYTRA_KEY);
            }
            if (boosting) {
                tickBoost(mc, player);
                return;
            }
        }

        if (armed && stillWanted(mc, player, trigger)) {
            tickFire(mc, player);
            return;
        }
        if (armed) {
            armed = false;
            trigger = Trigger.NONE;
            nextFireNanos = 0L;
        }
        if (stashIndex >= 0) {
            restore(mc, player);
        }
    }

    /** 断线、换世界、死亡：状态清空。物品随旧玩家一起没了，不需要也不应该再去动它。 */
    public void reset() {
        boosting = false;
        boostTrigger = Trigger.NONE;
        boostTicks = 0;
        useCooldown = 0;
        glideRetryCooldown = 0;
        boostConsumed = false;
        armed = false;
        firing = false;
        trigger = Trigger.NONE;
        nextFireNanos = 0L;
        elytraHeld = false;
        elytraHeldTicks = 0;
        restoreAttempts = 0;
        clearStash();
    }

    // ═══════════════════════════════════════════════════════════════
    // 起跳助推
    // ═══════════════════════════════════════════════════════════════

    /**
     * 是否该由 R 起手：长按判定了、穿着鞘翅、背包里还有烟花。
     *
     * <p>不限制竖直速度：站在地上、跳起上升、以及<b>下落中</b>都算——从滑翔里按 R 换掉鞘翅之后
     * 人正是在往下掉，那一段恰恰最需要「下一 tick 就把烟花按上」。也不排除已在滑翔的情形，
     * 由 {@link #onClientTick} 分流成护航。</p>
     */
    private boolean canStartByElytraKey(MinecraftClient mc, ClientPlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.glideBoost) {
            return false;
        }
        if (!elytraHeld || boostConsumed || elytraHeldTicks < BOOST_HOLD_TICKS) {
            return false;
        }
        // 上一轮的副手还没还回去（比如刚关界面）：先让它还完，别把 stash 记录覆盖掉
        if (stashIndex >= 0) {
            return false;
        }
        if (mc.options == null || mc.interactionManager == null || mc.currentScreen != null) {
            return false;
        }
        if (!player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA)) {
            return false;
        }
        return hasFirework(player);
    }

    /** 开始助推：把副手换成烟花，然后等 tickBoost 一拍一拍地按右键。 */
    private void startBoost(MinecraftClient mc, ClientPlayerEntity player, Trigger origin) {
        // 无论成功与否，这次按下 R 的助推机会就用掉了，松手才能再来
        boostConsumed = true;
        if (!arm(mc, player, origin)) {
            return;
        }
        boosting = true;
        boostTrigger = origin;
        boostTicks = 0;
        // 第一发不等：这一 tick 末尾就试一次，玩家感觉不到「先等一下」
        useCooldown = 0;
        glideRetryCooldown = 0;
    }

    private void tickBoost(MinecraftClient mc, ClientPlayerEntity player) {
        boostTicks++;
        // 开着界面（背包、聊天…）时不要替玩家按右键：那是原版也不会做的事
        if (mc.currentScreen != null || !boostWanted(mc, player)) {
            endBoost(mc, player);
            return;
        }

        if (!player.isGliding()) {
            // 还没滑翔：持续按右键。原版烟花在非滑翔状态本来就不消耗，这一下只是把「按住」
            // 提前摆好，真正用上是在滑翔成立的那一刻
            if (useCooldown > 0) {
                useCooldown--;
            }
            if (useCooldown <= 0) {
                useOffhand(mc, player);
                useCooldown = USE_INTERVAL_TICKS;
            }
            return;
        }

        // 滑翔了：打第一发，打出去就算助推完成。失败时按 4 tick 再试，
        // 不要每 tick 都重发——真被拒绝的话那就是一秒钟二十个包
        if (glideRetryCooldown > 0) {
            glideRetryCooldown--;
            return;
        }
        int flight = fireOffhand(mc, player);
        if (flight <= 0) {
            glideRetryCooldown = USE_INTERVAL_TICKS;
            return;
        }
        boosting = false;
        useCooldown = 0;
        glideRetryCooldown = 0;
        boostTicks = 0;
        if (isHeld(mc, boostTrigger)) {
            // 起手那一下还按着（R 或右键）：直接进护航，下一次发射按这一发的飞行时间排
            armed = true;
            trigger = boostTrigger;
            nextFireNanos = System.nanoTime() + Math.max(1, flight) * NANOS_PER_SECOND;
        } else {
            armed = false;
            trigger = Trigger.NONE;
            nextFireNanos = 0L;
            // 不在这一 tick 立刻归还：刚打出去的那一发是服务端扣的，客户端手里还是旧数量，
            // 这时候去点击就会和服务端的槽位状态差一拍。留到下一 tick（stashIndex 还挂着，
            // onClientTick 会接着调 restore），等同步包先落地
        }
        boostTrigger = Trigger.NONE;
    }

    /** 助推是否还该继续：起手那个键还按着、鞘翅还在、烟花还有。 */
    private boolean boostWanted(MinecraftClient mc, ClientPlayerEntity player) {
        if (!isHeld(mc, boostTrigger)) {
            return false;
        }
        // 超时只管 R：它是「换鞘翅」的副产物，不能一直占着副手。右键是玩家自己按住的，
        // 按多久就该护航多久，到点收手再四 tick 后重来只会让副手一直闪
        if (boostTrigger == Trigger.ELYTRA_KEY && boostTicks > BOOST_TIMEOUT_TICKS) {
            return false;
        }
        if (!player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA)) {
            return false;
        }
        // 右键起手的那一路和「接管右键」的前提保持一致：主手不是剑斧了，右键就该还给原版
        // （放方块、开箱子），副手也顺势空出来。R 那一路不看主手——R 不与物品使用冲突
        if (boostTrigger == Trigger.USE_KEY) {
            WeaponKind kind = WeaponScanner.kindOf(player.getMainHandStack());
            if (kind != WeaponKind.SWORD && kind != WeaponKind.AXE) {
                return false;
            }
        }
        return hasFirework(player);
    }

    private void endBoost(MinecraftClient mc, ClientPlayerEntity player) {
        boosting = false;
        boostTrigger = Trigger.NONE;
        boostTicks = 0;
        useCooldown = 0;
        glideRetryCooldown = 0;
        if (armed) {
            armed = false;
            trigger = Trigger.NONE;
            nextFireNanos = 0L;
        }
        if (stashIndex >= 0) {
            restore(mc, player);
        }
    }

    /**
     * 只对副手点一下右键。
     *
     * <p>和护航的 {@code doItemUse} 不同：这里主手可能是食物、方块、弓，整套 {@code doItemUse}
     * 会把它们吃掉或放下。助推要的只是「副手那摞烟花被按了一下」，所以直接走
     * {@code interactItem(OFF_HAND)}——原版 {@code doItemUse} 落到副手时做的也正是这一句。</p>
     */
    private void useOffhand(MinecraftClient mc, ClientPlayerEntity player) {
        if (mc.interactionManager == null) {
            return;
        }
        if (!isFirework(player.getOffHandStack()) && !refill(mc, player)) {
            return;
        }
        firing = true;
        try {
            ActionResult result = mc.interactionManager.interactItem(player, Hand.OFF_HAND);
            if (result.isAccepted()) {
                player.swingHand(Hand.OFF_HAND);
            }
        } finally {
            firing = false;
        }
    }

    /**
     * 滑翔中的第一发：打出去并确认原版真的接受了这次使用。
     *
     * <p>判断不能用「那摞烟花的数量少了没有」：{@code FireworkRocketItem#use} 的扣减包在
     * {@code world instanceof ServerWorld} 分支里，客户端这一 tick 读到的 {@code getCount()}
     * 还是老数字，要等服务端同步才变。真按数量判断就会以为没发出去，下一 tick 再发——一秒内能把
     * 一摞全打光。滑翔状态下原版固定返回 {@code SUCCESS}，认这个返回值才是准的。</p>
     *
     * @return 这一发的飞行时间（1/2/3），没打出去返回 0
     */
    private int fireOffhand(MinecraftClient mc, ClientPlayerEntity player) {
        if (mc.interactionManager == null) {
            return 0;
        }
        if (!isFirework(player.getOffHandStack()) && !refill(mc, player)) {
            return 0;
        }
        ItemStack before = player.getOffHandStack();
        if (!isFirework(before)) {
            return 0;
        }
        int flight = flightDuration(before);
        ActionResult result;
        firing = true;
        try {
            result = mc.interactionManager.interactItem(player, Hand.OFF_HAND);
            if (result.isAccepted()) {
                player.swingHand(Hand.OFF_HAND);
            }
        } finally {
            firing = false;
        }
        return result.isAccepted() ? flight : 0;
    }

    // ═══════════════════════════════════════════════════════════════
    // 滑翔护航
    // ═══════════════════════════════════════════════════════════════

    /**
     * 护航是否还该继续。
     *
     * <p>右键那条要求主手是剑/斧——它本来就只在「剑/斧没有右键用途」的前提下接管；鞘翅键那条
     * 不看主手，因为 R 不与任何物品的使用动作冲突，起跳助推也允许手上拿着别的东西。</p>
     */
    private boolean stillWanted(MinecraftClient mc, ClientPlayerEntity player, Trigger source) {
        if (mc.options == null || mc.interactionManager == null) {
            return false;
        }
        if (!isHeld(mc, source) || !player.isGliding()) {
            return false;
        }
        if (source == Trigger.ELYTRA_KEY) {
            return true;
        }
        WeaponKind kind = WeaponScanner.kindOf(player.getMainHandStack());
        return kind == WeaponKind.SWORD || kind == WeaponKind.AXE;
    }

    /** 这一路护航/助推的起手键此刻是否还按着。 */
    private boolean isHeld(MinecraftClient mc, Trigger source) {
        return switch (source) {
            case USE_KEY -> mc != null && mc.options != null && mc.options.useKey.isPressed();
            case ELYTRA_KEY -> elytraHeld;
            case NONE -> false;
        };
    }

    private void tickFire(MinecraftClient mc, ClientPlayerEntity player) {
        long now = System.nanoTime();
        if (now < nextFireNanos) {
            return;
        }
        ItemStack offhand = player.getOffHandStack();
        if (!isFirework(offhand) && !refill(mc, player)) {
            // 副手空了、背包也没有烟花：不再发射，等松开按键把原物品换回去
            return;
        }
        int flight = flightDuration(player.getOffHandStack());
        if (trigger == Trigger.ELYTRA_KEY) {
            // R 托管不挑主手：主手拿着食物/方块时走 doItemUse 会去用主手，得直接点副手
            int fired = fireOffhand(mc, player);
            if (fired <= 0) {
                // 没打出去：隔 200ms 再试，别每 tick 重发一个包
                nextFireNanos = now + NANOS_PER_SECOND / 5;
                return;
            }
            flight = fired;
        } else {
            fire(mc);
        }
        nextFireNanos = now + Math.max(1, flight) * NANOS_PER_SECOND;
    }

    /** 走原版 {@code doItemUse}：主手剑/斧没有使用动作，原版自己会落到副手那摞烟花上。 */
    private void fire(MinecraftClient mc) {
        firing = true;
        try {
            ((MinecraftClientAccessor) mc).oneswap$doItemUse();
        } finally {
            firing = false;
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 副手的借与还
    // ═══════════════════════════════════════════════════════════════

    /** 进入护航/助推：确保副手是烟花。副手本来就是烟花时不动任何物品。 */
    private boolean arm(MinecraftClient mc, ClientPlayerEntity player, Trigger origin) {
        // 上一轮的归还还没走完（正在等服务端确认、或还在重试）：这时候借新的一摞会把暂存记录
        // 覆盖掉，原来那件副手物品就再也还回去了。让它先走完
        if (stashIndex >= 0) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        ItemStack offhand = player.getOffHandStack();
        if (isFirework(offhand)) {
            armed = true;
            trigger = origin;
            stashedItem = null;
            restoreAttempts = 0;
            confirmTicks = 0;
            nextFireNanos = 0L;
            return true;
        }
        PlayerScreenHandler handler = player.playerScreenHandler;
        if (player.currentScreenHandler != handler) {
            return false;
        }
        int offhandSlot = InventorySwapper.findScreenSlot(handler, inventory, PlayerInventory.OFF_HAND_SLOT);
        int source = findFirework(inventory, inventory.getSelectedSlot());
        if (offhandSlot < 0 || source < 0) {
            return false;
        }
        int sourceSlot = InventorySwapper.findScreenSlot(handler, inventory, source);
        if (sourceSlot < 0 || sourceSlot == offhandSlot) {
            return false;
        }
        // 副手原本空就是 null：收尾时据此判断「目标是让副手重新空出来」
        Item original = offhand.isEmpty() ? null : offhand.getItem();
        if (!swapOffhandWith(mc, player, handler, offhandSlot, sourceSlot)
                || !isFirework(player.getOffHandStack())) {
            return false;
        }
        armed = true;
        trigger = origin;
        stashIndex = source;
        stashedItem = original;
        restoreAttempts = 0;
        confirmTicks = 0;
        nextFireNanos = 0L;
        return true;
    }

    /** 一摞放完了，从背包里再换一摞到副手；原副手物品仍留在 {@link #stashIndex}。 */
    private boolean refill(MinecraftClient mc, ClientPlayerEntity player) {
        PlayerInventory inventory = player.getInventory();
        PlayerScreenHandler handler = player.playerScreenHandler;
        if (player.currentScreenHandler != handler) {
            return false;
        }
        int offhandSlot = InventorySwapper.findScreenSlot(handler, inventory, PlayerInventory.OFF_HAND_SLOT);
        int source = findFirework(inventory, inventory.getSelectedSlot());
        if (offhandSlot < 0 || source < 0 || source == stashIndex) {
            return false;
        }
        int sourceSlot = InventorySwapper.findScreenSlot(handler, inventory, source);
        if (sourceSlot < 0) {
            return false;
        }
        return swapOffhandWith(mc, player, handler, offhandSlot, sourceSlot)
                && isFirework(player.getOffHandStack());
    }

    /**
     * 把副手与背包里的某一格对调，等价于玩家对着那一格按 <b>F 键</b>（换手）。
     *
     * <p>一次 {@code SWAP} 点击，不经过光标——这是副手借还唯一该用的搬运方式。以前那套
     * 「拿起 → 点目标格 → 放回」三步都压在光标上，客户端只要残留一点光标影子就全歪；换成 SWAP
     * 之后只取决于这两个槽位，目标格空不空都成立。</p>
     *
     * <p>当初「原副手为空时烟花回不去」的真正成因是 IPN 的自动补充（见 {@link IpnCompat}），
     * 不是搬运方式本身；但 SWAP 仍然比三次 PICKUP 更短、更不容易被别的模组插进来。</p>
     *
     * <p>前置判定与服务端 SWAP 分支逐条对齐（目标格取得出、目标格放得进副手那件），通不过就
     * 一格都不点，免得发出一个必被拒的包。</p>
     *
     * @return 点击已发出且客户端本地换出了预期结果（真正的确认仍由 {@link #restore} 负责）
     */
    private static boolean swapOffhandWith(MinecraftClient mc, ClientPlayerEntity player,
                                           PlayerScreenHandler handler, int offhandSlot, int targetSlot) {
        if (mc.interactionManager == null) {
            return false;
        }
        Slot off = handler.getSlot(offhandSlot);
        Slot target = handler.getSlot(targetSlot);
        if (!off.canTakeItems(player) || !target.canTakeItems(player)) {
            return false;
        }
        // 目标格空着时服务端不看 canInsert；有东西时要求放得进副手那件（两格互换）
        if (!target.getStack().isEmpty() && !target.canInsert(player.getOffHandStack())) {
            return false;
        }
        return InventorySwapper.swapWithOffhand(mc, player, handler, targetSlot);
    }

    /**
     * 收尾：把暂存的副手原物换回去。条件不满足就留到下一 tick 再试。
     *
     * <p>两种情形共用同一次搬运——{@link InventorySwapper#swapWithOffhand}，等价于对着目标格按 F 键：</p>
     * <ul>
     *   <li><b>原副手是空的</b>（{@code stashedItem == null}）：目标就是「副手重新空出来」，
     *       把副手现在那摞烟花搬回暂存格；那一格被玩家临时占用了，就另找一个空背包格。</li>
     *   <li><b>原副手有东西</b>：暂存格还是当初那件就两格互换，原物回副手、烟花回原位；
     *       那一格已经换了别的东西，说明玩家自己整理过背包，原物不再强塞回去，只把烟花挪进背包。</li>
     * </ul>
     *
     * <p>背包满到连一个能放下烟花的空格都没有时<b>不算失败</b>：记录留着等玩家腾位置，物品安静地
     * 留在副手上。最多等 {@link #RESTORE_WAIT_TICKS} tick，之后再放弃并记一行警告——物品仍在副手，
     * 不会丢，但至少不会让这条记录一直挂着、把下一次起手挡在外面。</p>
     *
     * <p>早先这一块是「多轮重试 + 快捷移动兜底 + 两端状态探针」，那是把 IPN 每 tick 把烟花塞回副手
     * 误判成了「服务端不认这次点击」。真正的成因在 {@link IpnCompat} 里解决之后，这些兜底连同
     * 探针一起删掉了：现在只剩「搬一次 → 隔几 tick 回看 → 没生效再搬」。</p>
     */
    private void restore(MinecraftClient mc, ClientPlayerEntity player) {
        PlayerScreenHandler handler = player.playerScreenHandler;
        // 界面开着：槽位编号属于别的容器，这时候点会点错地方，等关掉再来
        if (player.currentScreenHandler != handler) {
            return;
        }

        // 上一次点击还在等服务端的回包：这一段只等，不重复点——SWAP 是可逆的，
        // 万一它其实已经生效、只是包慢了，再点一次正好把它换回去
        if (confirmTicks > 0) {
            if (--confirmTicks > 0) {
                return;
            }
            if (isRestored(player)) {
                clearStash();
                return;
            }
            LOGGER.debug("[OneSwap] Offhand swap not acknowledged by the server, retrying");
        }

        ItemStack offhand = player.getOffHandStack();
        // 副手既不是空的也不是烟花：玩家自己往副手塞了东西，尊重他的操作
        if (!offhand.isEmpty() && !isFirework(offhand)) {
            clearStash();
            return;
        }
        if (stashedItem == null && offhand.isEmpty()) {
            // 副手本来就是空的、烟花也刚好用完：已经是目标状态
            clearStash();
            return;
        }

        PlayerInventory inventory = player.getInventory();
        int offhandSlot = InventorySwapper.findScreenSlot(handler, inventory, PlayerInventory.OFF_HAND_SLOT);
        int target = offhandSlot < 0 ? -1 : pickRestoreTarget(handler, inventory, offhandSlot, offhand);
        if (target < 0) {
            // 背包满：等玩家腾出位置，不计入点击失败
            if (++restoreWaitTicks > RESTORE_WAIT_TICKS) {
                LOGGER.warn("[OneSwap] Still no room for the offhand stack after {} ticks; leaving it in the offhand",
                        RESTORE_WAIT_TICKS);
                clearStash();
            }
            return;
        }
        restoreWaitTicks = 0;
        if (++restoreAttempts > RESTORE_MAX_ATTEMPTS) {
            LOGGER.warn("[OneSwap] Could not return the offhand item within {} ticks; it stays in the inventory",
                    RESTORE_MAX_ATTEMPTS);
            clearStash();
            return;
        }
        if (swapOffhandWith(mc, player, handler, offhandSlot, target)) {
            confirmTicks = CONFIRM_TICKS;
        }
    }

    /**
     * 该把副手那摞放到哪一格：能放回原位就放回原位，否则找一个空格。
     *
     * @return 屏幕槽位号；-1 表示背包里没有能收下它的地方
     */
    private int pickRestoreTarget(PlayerScreenHandler handler, PlayerInventory inventory,
                                  int offhandSlot, ItemStack moving) {
        int stashSlot = stashIndex < 0 ? -1 : InventorySwapper.findScreenSlot(handler, inventory, stashIndex);
        if (stashSlot >= 0) {
            ItemStack stored = handler.getSlot(stashSlot).getStack();
            if (stored.isEmpty()) {
                return stashSlot;
            }
            // 原物还躺在那一格：两格互换正好各回各位
            if (stashedItem != null && stored.isOf(stashedItem)) {
                return stashSlot;
            }
        }
        return findFreeSlot(handler, inventory, offhandSlot, moving);
    }

    /**
     * 目标状态是否已经达成：副手空了，或者原来那件回到了副手。
     *
     * <p>只要副手不再攥着烟花，这一轮就算结束。原物没回到手上（玩家整理过背包、原位已被占）
     * 时它也还在背包里，不会丢——比起为了「精确复位」把客户端和服务端来回搅，宁可认这个结果。</p>
     */
    private boolean isRestored(ClientPlayerEntity player) {
        ItemStack offhand = player.getOffHandStack();
        if (offhand.isEmpty()) {
            return true;
        }
        return stashedItem != null && offhand.isOf(stashedItem);
    }

    private void clearStash() {
        stashIndex = -1;
        stashedItem = null;
        restoreAttempts = 0;
        restoreWaitTicks = 0;
        confirmTicks = 0;
    }

    /**
     * 找一个能放下一整摞东西的空背包格（屏幕槽位号），跳过指定槽与当前选中的快捷栏格。
     *
     * <p>主背包优先，主背包满了才退到快捷栏：那九格是玩家用数字键直接摸的，
     * 归还一摞烟花不值得占掉其中一格。</p>
     */
    private static int findFreeSlot(PlayerScreenHandler handler, PlayerInventory inventory,
                                    int excludedSlot, ItemStack moving) {
        int selected = inventory.getSelectedSlot();
        int found = scanFreeSlot(handler, inventory, excludedSlot, moving, selected, WeaponScanner.HOTBAR_SIZE);
        return found >= 0 ? found : scanFreeSlot(handler, inventory, excludedSlot, moving, selected, 0);
    }

    private static int scanFreeSlot(PlayerScreenHandler handler, PlayerInventory inventory,
                                    int excludedSlot, ItemStack moving, int selected, int minIndex) {
        for (int i = 0; i < handler.slots.size(); i++) {
            if (i == excludedSlot) {
                continue;
            }
            Slot slot = handler.slots.get(i);
            if (slot.inventory != inventory) {
                continue;
            }
            int index = slot.getIndex();
            if (index >= PlayerInventory.MAIN_SIZE || index < minIndex || index == selected) {
                continue;
            }
            if (slot.getStack().isEmpty() && slot.canInsert(moving)) {
                return i;
            }
        }
        return -1;
    }

    // ═══════════════════════════════════════════════════════════════
    // 烟花识别
    // ═══════════════════════════════════════════════════════════════

    private static boolean isFirework(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.isOf(Items.FIREWORK_ROCKET);
    }

    /** 副手已经是烟花，或者背包（不含当前选中的快捷栏格）里还有一摞。 */
    private static boolean hasFirework(ClientPlayerEntity player) {
        if (isFirework(player.getOffHandStack())) {
            return true;
        }
        PlayerInventory inventory = player.getInventory();
        return findFirework(inventory, inventory.getSelectedSlot()) >= 0;
    }

    /**
     * 烟花火箭的飞行时间（1/2/3）。没写这个组件时按原版默认的 1 算。
     *
     * <p>它就等于「这一发能推多久」：原版推力时长按飞行时间算，所以护航的续发间隔直接取
     * 这个秒数，一发接一发不断档。</p>
     */
    private static int flightDuration(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 1;
        }
        FireworksComponent fireworks = stack.get(DataComponentTypes.FIREWORKS);
        return fireworks == null ? 1 : Math.max(1, fireworks.flightDuration());
    }

    /**
     * 在背包里找一摞烟花，返回 {@link PlayerInventory} 索引，找不到返回 -1。
     *
     * @param exclude 要跳过的格（当前选中的快捷栏格——那是主手，换了会把剑挤走）
     */
    private static int findFirework(PlayerInventory inventory, int exclude) {
        if (inventory == null) {
            return -1;
        }
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            if (index == exclude) {
                continue;
            }
            if (isFirework(inventory.getStack(index))) {
                return index;
            }
        }
        return -1;
    }
}
