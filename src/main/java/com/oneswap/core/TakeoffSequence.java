package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

/**
 * F 键起飞流程：穿上鞘翅 → 起跳 → 到顶点展翼 → 烟花护航。
 *
 * <p>点按和长按共用同一段前缀，区别只在收尾：点按穿上鞘翅就结束，长按照常起飞。
 * 起飞之后怎么收，分两种情形：从地面起跳时松手还会按 {@code takeoffMinEscortMs}
 * 多飞一段（离地保障）；已经在滑翔时按 F 只是「空中点火」，按住才续发，松手立刻
 * 把副手还回去，和按住右键护航的手感一致。</p>
 *
 * <p>起跳不自己写速度，而是往 {@code PlayerInput} 注入<b>一 tick</b>的 jump，让原版
 * {@code ClientPlayerEntity#tickMovement} 走它自己的跳跃逻辑（疾跑跳的横向加速、自动
 * 跳跃、服务端校验全都保持原样），也不动玩家的空格键位。</p>
 *
 * <p><b>展翼不再模拟「双击空格」。</b>原版展翼要求 {@code jump && !上一 tick 的 jump}，
 * 所以早先的做法是注入「点亮 → 压灭 → 再点亮」。那等于在 100ms 内按了两次空格：创造模式
 * 的飞行开关看的是同一个信号——{@code abilityResyncCountdown} 记 7 tick，第二个上升沿
 * 落进这个窗口就把玩家切成悬停，滑翔反而起不来。现在第二步改为由本类直接调
 * {@link ClientPlayerEntity#checkGliding()} 并按原版路径发 {@code START_FALL_FLYING}，
 * 整条流程只剩一次 jump 上升沿。</p>
 *
 * <p><b>为什么必须等到顶点。</b>跳跃初速是 {@code JUMP_STRENGTH} 属性（默认 0.42 格/tick），
 * 之后每 tick 走 {@code v = (v - 0.08) * 0.98}：0.42 → 0.333 → 0.248 → 0.165 → 0.083 →
 * 0.003 → -0.075。第 6 tick 速度转负，此刻累计高度 1.2522 格，就是原版跳跃的顶点。往前
 * 一格还在上升，展翼会把这段上升速度直接吃掉（滑翔态只按朝向结算），等于把 1.25 格的高度
 * 砍掉小半；顶点展翼，高度先吃满，烟花推力再接上去。这也解释了手感差异：早先两 tick 展翼
 * 是在半空中把上升势头掐掉。</p>
 *
 * <p>顶点用「竖直速度 ≤ 0」判定，而不是写死 300ms：跳跃强化每级 +0.1 初速，一级约 8 tick、
 * 二级约 10 tick 才到顶点，速度判定自动跟上。配置里的 {@code takeoffDeployMs} 只是
 * 「不早于多少毫秒」的下限，默认 300ms 与无强化时正好重合。</p>
 *
 * <p><b>顶点等待只对「自己起跳」有效。</b>流程从空中接管时（下落中按 F、走下悬崖、离开载具）
 * 没有本类注入的上升段，竖直速度本来就是负的，展翼不必再等。这一条把坠落中穿鞘翅的
 * 展翼时延从「长按判定 + 300ms」压到「长按判定 + 1 tick」。</p>
 */
public final class TakeoffSequence {
    private static final TakeoffSequence INSTANCE = new TakeoffSequence();

    /** 等顶点等不到时的兜底：跳跃强化再高，1 秒也够；浮空/被粘住则按失败处理。 */
    private static final int DEPLOY_TIMEOUT_TICKS = 20;
    /** 等服务端确认滑翔的上限；本地点亮 flag 后通常 1 tick 内就成立，留足余量给高延迟。 */
    private static final int GLIDE_WAIT_TICKS = 12;
    /** 注入没被消费（mixin 未生效、玩家卡在界面里）时的兜底 tick 数。 */
    private static final int JUMP_GUARD_TICKS = 2;
    /**
     * 已经在滑翔时按 F 的最短护航：只够把按下那一下的一发打出去，松手立刻还副手。
     *
     * <p>空中点火不需要「离地保障」——人本来就在飞，少飞 0.1 秒不会摔。这和右键护航
     * 的语义一致：按住就续发，松开就收。真正的「起跳保障」只在从地面起跳那条路径上给。</p>
     */
    private static final int AIR_ESCORT_TICKS = 2;

    private enum Phase {
        IDLE, CHARGING, JUMPING, ASCENT, GLIDE_WAIT, ESCORT
    }

    private ClientPlayerEntity activePlayer;
    private ClientWorld activeWorld;
    private Phase phase = Phase.IDLE;
    private int chargeTicks;
    /** 还要点亮几 tick 的 jump；起跳只需要一 tick，第二 tick 起就是空中了。 */
    private int jumpTicks;
    /** 起跳后的第几 tick（起跳那一下记 1），用于判「还不该展翼」与「已经到顶点」。 */
    private int airTicks;
    /** 本流程是否包含自己注入的起跳；false 表示从空中接管（下落中、走下悬崖、离开载具）。 */
    private boolean jumped;
    private int waitTicks;

    private TakeoffSequence() {
    }

    public static TakeoffSequence getInstance() {
        return INSTANCE;
    }

    // ═══════════════════════════════════════════════════════════════
    // 对外入口
    // ═══════════════════════════════════════════════════════════════

    /** 按下边沿：先穿装备，再进入长按等待。 */
    public void onPress(MinecraftClient mc) {
        updateContext(mc);
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || mc.player == null || mc.world == null
                || mc.interactionManager == null || mc.currentScreen != null) {
            return;
        }
        ClientPlayerEntity player = mc.player;
        if (player.isSpectator() || !player.isAlive() || player.hasVehicle()) {
            return;
        }
        if (!wearsElytra(player)) {
            // 穿上鞘翅：这是 F 点按的全部内容，长按只是接着往下走。
            // 它属于「胸甲槽由 F 管」这条基本语义，和起飞开关无关
            ElytraSwapper.Result result = ElytraSwapper.equip(mc);
            if (result != ElytraSwapper.Result.SWAPPED) {
                if (result == ElytraSwapper.Result.NO_ELYTRA) {
                    notify(mc, "oneswap.elytra.noElytra");
                }
                return;
            }
            SwapController.getInstance().onElytraEquipped(mc);
        }
        // 起飞关掉时就停在「穿好了」这一步；往下都是飞行逻辑
        if (!cfg.takeoff) {
            return;
        }
        // 右键护航正在占用副手：等它收尾，别把两组副手交换叠在一起
        if (GlideFirework.getInstance().isActive()) {
            return;
        }
        // 已经在滑翔：不需要再跳，直接把护航接过来。
        // 这是「空中点火」而不是「起飞」：按住才续发，松开立刻还副手
        if (player.isGliding()) {
            startEscort(mc, player, true, AIR_ESCORT_TICKS);
            return;
        }
        chargeTicks = 0;
        phase = Phase.CHARGING;
    }

    /**
     * 胸甲槽空了（R 把鞘翅脱了下来）。
     *
     * <p>不管流程走到哪一步都直接收场：还没起跳的不跳了，起跳中的不再注入，等展翼的也不
     * 再等。脱鞘翅是 PVP 的关键动作（停下滑翔、下坠接重锤），不能因为流程在跑就被无视；
     * 反过来，流程也不该为它弹一句「起飞失败」——这是玩家主动做的选择。</p>
     *
     * <p>护航会话与副手已在 {@link ElytraSwapper#unequip} 里先一步收掉——副手必须先还清，
     * 否则脱下来的鞘翅会占掉烟花原来的格子。这里只剩状态归位与按键状态清理。</p>
     */
    public void onElytraRemoved(MinecraftClient mc) {
        if (phase == Phase.IDLE) {
            return;
        }
        phase = Phase.IDLE;
        chargeTicks = 0;
        jumpTicks = 0;
        airTicks = 0;
        jumped = false;
        waitTicks = 0;
        // 松开语义交给护航：让它按「最短护航」收尾，或者立刻结束
        GlideFirework.getInstance().setTakeoffHeld(false);
    }

    /** 松开边沿：只终止还在等待的那一段；已经起飞的部分照常完成。 */
    public void onRelease(MinecraftClient mc) {
        if (phase == Phase.CHARGING) {
            phase = Phase.IDLE;
        }
    }

    /** 每 tick 推进。{@code keyDown} 是起飞键当前是否按住。 */
    public void onClientTick(MinecraftClient mc, boolean keyDown) {
        if (phase == Phase.IDLE) {
            updateContext(mc);
            return;
        }
        ClientPlayerEntity player = mc.player;
        OneSwapConfig cfg = OneSwapConfig.get();
        if (player == null || mc.world == null || !player.isAlive()
                || !cfg.enabled || !cfg.takeoff) {
            reset();
            return;
        }
        updateContext(mc);
        if (phase == Phase.IDLE) {
            return;
        }

        switch (phase) {
            case CHARGING -> {
                if (!keyDown) {
                    // 点按：装备已经穿好，流程到此为止
                    phase = Phase.IDLE;
                    return;
                }
                chargeTicks++;
                if (chargeTicks >= holdTicks(cfg)) {
                    beginTakeoff(mc, player);
                }
            }
            case JUMPING -> {
                // 已经进入滑翔（按键时人本来就在空中）：不必再跳，按空中点火处理
                if (player.isGliding()) {
                    jumpTicks = 0;
                    startEscort(mc, player, keyDown, AIR_ESCORT_TICKS);
                    return;
                }
                if (jumpTicks > 0) {
                    // jumpTicks 由 mixin 消费；这里只管兜底，别永远停在起跳段
                    if (++waitTicks > JUMP_GUARD_TICKS) {
                        fail(mc);
                    }
                    return;
                }
                // 这一 tick 就是起跳那一下，算作「空中第 1 tick」：
                // 之后 airTicks=6 时正好是 300ms、也正好是原版跳跃的顶点
                airTicks = 1;
                phase = Phase.ASCENT;
            }
            case ASCENT -> {
                if (player.isGliding()) {
                    startEscort(mc, player, keyDown, AIR_ESCORT_TICKS);
                    return;
                }
                // 起跳那个上升沿有可能正好落进创造模式的飞行开关窗口（玩家刚在按空格），
                // 结果被切成悬停。起飞流程的语义是「不悬停」，发现就立刻退回
                undoCreativeHover(player);
                airTicks++;
                // 起跳没发生（头顶顶了方块、脚被粘住、原地起跳撞回地面）：等下去也不会好
                if (player.isOnGround() && airTicks > 1) {
                    fail(mc);
                    return;
                }
                // 竖直速度转负就是顶点。自己起跳的那一段必须等到顶点，配置的延时是下限，
                // 跳跃强化会自动往后推；从空中接管的没有上升段要保，速度一向下就展翼——
                // 坠落中那 300ms 只是白等
                boolean atApex = player.getVelocity().y <= 0.0;
                if ((atApex && (!jumped || airTicks >= deployTicks(cfg))) || airTicks >= DEPLOY_TIMEOUT_TICKS) {
                    deploy(mc, player, keyDown);
                }
            }
            case GLIDE_WAIT -> {
                if (player.isGliding()) {
                    startEscort(mc, player, keyDown, escortTicks(cfg));
                } else if (++waitTicks > GLIDE_WAIT_TICKS) {
                    fail(mc);
                }
            }
            case ESCORT -> {
                GlideFirework.getInstance().setTakeoffHeld(keyDown);
                if (!GlideFirework.getInstance().isActive()) {
                    phase = Phase.IDLE;
                }
            }
            case IDLE -> {
            }
        }
    }

    /**
     * 供 mixin 调用：这一 tick 要不要把 {@code PlayerInput.jump} 点亮。
     *
     * <p>整个流程只点亮一次——就是起跳那一下。展翼不靠第二下空格，见类注释。</p>
     */
    public boolean consumeJumpInjection(ClientPlayerEntity player) {
        if (phase != Phase.JUMPING || player != activePlayer || jumpTicks <= 0) {
            return false;
        }
        if (player.isGliding()) {
            jumpTicks = 0;
            return false;
        }
        jumpTicks--;
        return true;
    }

    public void reset() {
        activePlayer = null;
        activeWorld = null;
        phase = Phase.IDLE;
        chargeTicks = 0;
        jumpTicks = 0;
        airTicks = 0;
        jumped = false;
        waitTicks = 0;
        // 流程没了，「按键还按着」这个状态也得一起清掉，否则下一次护航会误以为玩家一直在按
        GlideFirework.getInstance().setTakeoffHeld(false);
    }

    // ═══════════════════════════════════════════════════════════════
    // 内部
    // ═══════════════════════════════════════════════════════════════

    private void beginTakeoff(MinecraftClient mc, ClientPlayerEntity player) {
        // 等待期间玩家可能已经自己跳了：那就直接接护航，不要再灌一次 jump。
        // 人已经在飞，按空中点火算——松手就还副手
        if (player.isGliding()) {
            startEscort(mc, player, true, AIR_ESCORT_TICKS);
            return;
        }
        if (!wearsElytra(player)) {
            phase = Phase.IDLE;
            return;
        }
        // 创造模式悬停：canGlide() 的第一条就是 abilities.flying == false，先关掉再滑翔。
        // 长按门槛已经过了，所以点按穿装备那一下不会把悬停关掉
        undoCreativeHover(player);
        waitTicks = 0;
        if (player.isOnGround()) {
            jumped = true;
            jumpTicks = 1;
            phase = Phase.JUMPING;
            return;
        }
        // 已经在空中（走下悬崖、下落中按 F、刚从载具下来）：没有本流程注入的上升段，
        // 不补跳，也不套用顶点等待；ASCENT 只看竖直速度是否已经向下
        jumped = false;
        airTicks = 0;
        phase = Phase.ASCENT;
    }

    /**
     * 顶点展翼：本地过条件，然后照原版发 {@code START_FALL_FLYING}。
     *
     * <p>{@code checkGliding()} 就是原版 {@code tickMovement} 里用的那个判定
     * （未滑翔 + {@code canGlide()} + 不在水里），它顺便在本地把 {@code FALL_FLYING}
     * flag 点上——原版也是先调它再发包，这里顺序完全一致。手写包而不是等原版，是因为
     * 原版那条路径要求「jump 上升沿」，而我们不想再制造第二下空格。</p>
     */
    private void deploy(MinecraftClient mc, ClientPlayerEntity player, boolean keyDown) {
        if (player.isGliding()) {
            startEscort(mc, player, keyDown, AIR_ESCORT_TICKS);
            return;
        }
        if (!player.checkGliding()) {
            // 没穿鞘翅 / 在水里 / 骑乘 / 漂浮：本地就已经不成立，不必打搅服务端
            fail(mc);
            return;
        }
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendPacket(
                    new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
        }
        waitTicks = 0;
        phase = Phase.GLIDE_WAIT;
    }

    /**
     * 接上护航。
     *
     * <p>{@code minEscortTicks} 是「松开 F 之后还续发多少 tick」：从地面起跳时用配置值
     * （默认 1 秒），这一段是离地保障，点按起飞也不至于刚展翼就掉；已经在滑翔时按 F
     * 只是空中点火，用 {@link #AIR_ESCORT_TICKS}——刚好够把按下那一下的一发打出去，
     * 松手下一 tick 就把副手还回去，和右键护航的手感一致。</p>
     */
    private void startEscort(MinecraftClient mc, ClientPlayerEntity player, boolean keyDown, int minEscortTicks) {
        OneSwapConfig cfg = OneSwapConfig.get();
        // 护航关掉时，起飞本身照做，只是不碰副手
        if (!cfg.glideBoost) {
            phase = Phase.IDLE;
            return;
        }
        if (!GlideFirework.getInstance().startTakeoff(mc, player)) {
            // 副手里没有烟花、背包里也找不到：起飞照做，只是没有护航。
            // 真正的失败原因也可能是上一次副手恢复还没结算完，那种情况不打扰玩家
            if (!hasFirework(player)) {
                notify(mc, "oneswap.takeoff.noFirework");
            }
            phase = Phase.IDLE;
            return;
        }
        GlideFirework.getInstance().setMinEscortTicks(minEscortTicks);
        GlideFirework.getInstance().setTakeoffHeld(keyDown);
        phase = Phase.ESCORT;
    }

    /** 流程失败：提示一次并把状态清干净，不留下半截的注入。 */
    private void fail(MinecraftClient mc) {
        notify(mc, "oneswap.takeoff.failed");
        phase = Phase.IDLE;
        chargeTicks = 0;
        jumpTicks = 0;
        airTicks = 0;
        jumped = false;
        waitTicks = 0;
        GlideFirework.getInstance().setTakeoffHeld(false);
    }

    private void updateContext(MinecraftClient mc) {
        if (mc.player != activePlayer || mc.world != activeWorld) {
            reset();
            activePlayer = mc.player;
            activeWorld = mc.world;
        }
    }

    private static boolean wearsElytra(ClientPlayerEntity player) {
        return player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA);
    }

    /**
     * 关掉创造模式的悬停，并把能力状态同步给服务端。
     *
     * <p>两条原因：{@code canGlide()} 的第一条就是 {@code !abilities.flying}，悬停中永远
     * 展不了翼；而注入的那一下 jump 也可能正好落在飞行开关的窗口里（玩家刚按过空格），
     * 把「起跳」变成「开始悬停」。起飞流程一开就把这个状态压回去。</p>
     */
    private static void undoCreativeHover(ClientPlayerEntity player) {
        if (!player.getAbilities().flying) {
            return;
        }
        player.getAbilities().flying = false;
        player.sendAbilitiesUpdate();
    }

    /** 副手或主背包里还有没有烟花。只用来决定要不要提示，不参与能否起飞。 */
    private static boolean hasFirework(ClientPlayerEntity player) {
        if (player.getOffHandStack().isOf(Items.FIREWORK_ROCKET)) {
            return true;
        }
        PlayerInventory inventory = player.getInventory();
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            if (inventory.getStack(index).isOf(Items.FIREWORK_ROCKET)) {
                return true;
            }
        }
        return false;
    }

    private static int holdTicks(OneSwapConfig cfg) {
        return Math.max(1, cfg.takeoffHoldMs / 50);
    }

    private static int escortTicks(OneSwapConfig cfg) {
        return Math.max(0, cfg.takeoffMinEscortMs / 50);
    }

    /** 自己起跳时展翼前的空中 tick 下限（等价于顶点时刻）；从空中接管时不用，见 {@link #jumped}。 */
    private static int deployTicks(OneSwapConfig cfg) {
        return Math.max(1, cfg.takeoffDeployMs / 50);
    }

    private static void notify(MinecraftClient mc, String key) {
        if (!OneSwapConfig.get().showToggleMessage || mc.inGameHud == null) {
            return;
        }
        mc.inGameHud.setOverlayMessage(Text.translatable(key).formatted(Formatting.RED), false);
    }
}
