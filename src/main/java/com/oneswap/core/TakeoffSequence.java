package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.TakeoffMode;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

/**
 * F 键起飞流程：穿鞘翅 → 起跳 → 展翼 → 烟花护航。
 *
 * <p>点按只穿鞘翅，长按才起跳。起跳不自己写速度，而是经 {@link JumpInjection}
 * 点亮一 tick 的 jump，交给原版跳跃逻辑；展翼按 {@code takeoffDeployMs} 到点就走，最多等
 * 到竖直速度转负（跳跃顶点）兜底，再按原版路径发
 * {@code START_FALL_FLYING}。护航紧跟着在同一 tick 接上，第一发火箭与展翼同时出手，
 * 不留等待服务端确认的空白 tick。各阶段时长与取舍见 {@code docs/fireworks.md}。</p>
 *
 * <p>起飞之后怎么收尾由 {@link TakeoffMode} 决定：切换模式保持现状，鞘翅一直穿着、脱下交给 R；
 * 长按模式松手即换回胸甲 / 脱下鞘翅。长按模式飞长途时，滑翔中重新按一次疾跑键可以把本次
 * 锁定成持续滑翔，松手不再切回。</p>
 */
public final class TakeoffSequence {
    private static final TakeoffSequence INSTANCE = new TakeoffSequence();

    /** 展翼兜底：延时最多 1 秒，加顶点顺延也够；浮空/被粘住则按失败处理。 */
    private static final int DEPLOY_TIMEOUT_TICKS = 20;
    /** 注入没被消费（mixin 未生效、玩家卡在界面里）时的兜底 tick 数。 */
    private static final int JUMP_GUARD_TICKS = 2;
    /** 已经在滑翔时按 F 的最短护航：够打出按下那一下的一发，松手立刻还副手。 */
    private static final int AIR_ESCORT_TICKS = 2;

    private enum Phase {
        IDLE, CHARGING, JUMPING, ASCENT, ESCORT
    }

    private ClientPlayerEntity activePlayer;
    private ClientWorld activeWorld;
    private Phase phase = Phase.IDLE;
    private int chargeTicks;
    /** 起跳后的第几 tick（起跳那一下记 1），用于判「还不该展翼」与「已经到顶点」。 */
    private int airTicks;
    /** 本流程是否包含自己注入的起跳；false 表示从空中接管。 */
    private boolean jumped;
    private int waitTicks;
    /**
     * 本流程是一次起飞（含从空中接管），而不是「已经滑翔时按 F」的空中点火。
     *
     * <p>长按模式的松手脱鞘翅只认前者：空中点火本来就是按住续发、松手即收的补一发，
     * 顺手把鞘翅脱掉会很反直觉。</p>
     */
    private boolean takeoffFlow;
    /** 长按模式：本次已被疾跑键锁定，松手不再切回。 */
    private boolean latched;
    /** 疾跑键上一 tick 的状态，只用于取「滑翔中重新按下」的那一次上升沿。 */
    private boolean sprintHeld;

    private TakeoffSequence() {
    }

    public static TakeoffSequence getInstance() {
        return INSTANCE;
    }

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
        if (!ElytraSwapper.wears(player)) {
            // 穿上鞘翅属于「胸甲槽由 F 管」这条基本语义，和起飞开关无关
            ElytraSwapper.Result result = ElytraSwapper.equip(mc);
            if (result != ElytraSwapper.Result.SWAPPED) {
                if (result == ElytraSwapper.Result.NO_ELYTRA) {
                    Overlay.error(mc, "oneswap.elytra.noElytra");
                }
                return;
            }
            SwapController.getInstance().onElytraEquipped(mc);
        }
        if (!cfg.takeoff) {
            return;
        }
        // 右键护航正在占用副手：等它收尾，别把两组副手交换叠在一起
        if (GlideFirework.getInstance().isActive()) {
            return;
        }
        // 已经在滑翔：不需要再跳，直接把护航接过来（空中点火，松手即收）
        if (player.isGliding()) {
            takeoffFlow = false;
            startEscort(mc, player, true, AIR_ESCORT_TICKS);
            return;
        }
        chargeTicks = 0;
        phase = Phase.CHARGING;
    }

    /**
     * 胸甲槽空了（R 把鞘翅脱了下来）。
     *
     * <p>不管流程走到哪一步都直接收场，也不弹失败提示——脱鞘翅是玩家主动选择的连招。
     * 护航会话与副手已在 {@link ElytraSwapper#unequip} 里先一步收掉。</p>
     */
    public void onElytraRemoved(MinecraftClient mc) {
        if (phase != Phase.IDLE) {
            clearFlow();
        }
    }

    /**
     * 松开边沿：点按（还在等待）照旧只结束等待。
     *
     * <p>长按模式下松手就是这一趟的终点：起飞已经开始且没锁定过，就换回胸甲 / 脱下鞘翅；
     * 锁定过的不切回，空中点火那一路也不算一次起飞，两种都只是把流程收掉。</p>
     */
    public void onRelease(MinecraftClient mc) {
        if (phase == Phase.CHARGING) {
            phase = Phase.IDLE;
            return;
        }
        if (phase != Phase.JUMPING && phase != Phase.ASCENT && phase != Phase.ESCORT) {
            return;
        }
        if (OneSwapConfig.get().takeoffMode != TakeoffMode.HOLD) {
            return;
        }
        if (takeoffFlow && !latched) {
            releaseElytra(mc);
            return;
        }
        clearFlow();
    }

    /** 每 tick 推进。{@code keyDown} 是起飞键当前是否按住。 */
    public void onClientTick(MinecraftClient mc, boolean keyDown) {
        updateContext(mc);
        if (phase == Phase.IDLE) {
            return;
        }
        ClientPlayerEntity player = mc.player;
        OneSwapConfig cfg = OneSwapConfig.get();
        if (player == null || mc.world == null || !player.isAlive() || !cfg.enabled || !cfg.takeoff) {
            reset();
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
                if (chargeTicks >= Math.max(1, ticks(cfg.takeoffHoldMs))) {
                    beginTakeoff(mc, player);
                }
            }
            case JUMPING -> {
                // 已经进入滑翔（按键时人本来就在空中）：不必再跳，按空中点火处理
                if (player.isGliding()) {
                    JumpInjection.clear();
                    startEscort(mc, player, keyDown, AIR_ESCORT_TICKS);
                    return;
                }
                if (JumpInjection.isPending(player)) {
                    // 注入由 mixin 消费；这里只管兜底，别永远停在起跳段
                    if (++waitTicks > JUMP_GUARD_TICKS) {
                        fail(mc);
                    }
                    return;
                }
                // 这一 tick 就是起跳那一下，算作「空中第 1 tick」
                airTicks = 1;
                phase = Phase.ASCENT;
            }
            case ASCENT -> {
                if (player.isGliding()) {
                    startEscort(mc, player, keyDown, AIR_ESCORT_TICKS);
                    return;
                }
                // 起跳那个上升沿有可能正好落进创造模式的飞行开关窗口，结果被切成悬停
                undoCreativeHover(player);
                airTicks++;
                // 起跳没发生（头顶顶了方块、脚被粘住、原地起跳撞回地面）：等下去也不会好
                if (player.isOnGround() && airTicks > 1) {
                    fail(mc);
                    return;
                }
                // 展翼以配置延时为准，取「延时到」或「到顶点」两者先到的那一个：
                // 延时短就早展翼（护航火箭会补回高度，手感更跟手）；延时设得比顶点还长时，
                // 顶点兜底，不至于挂着上升速度一路滑翔下落。从空中接管的没有上升段，穿好就展翼。
                boolean delayElapsed = airTicks >= Math.max(1, ticks(cfg.takeoffDeployMs));
                boolean atApex = jumped && player.getVelocity().y <= 0.0;
                if (!jumped || delayElapsed || atApex || airTicks >= DEPLOY_TIMEOUT_TICKS) {
                    deploy(mc, player, keyDown, cfg);
                }
            }
            case ESCORT -> {
                GlideFirework.getInstance().setTakeoffHeld(keyDown);
                latchOnSprint(mc, player, cfg);
                // 切换模式：护航会话结束（松手、没烟花、关掉护航）就是流程终点。
                // 长按模式不在这里收尾：松手那一刻由 onRelease 定夺（切回 / 只是收掉），
                // 本方法跑在 onRelease 之前，提前归位会把它要用的状态抹掉
                if (cfg.takeoffMode != TakeoffMode.HOLD && !GlideFirework.getInstance().isActive()) {
                    phase = Phase.IDLE;
                }
            }
            case IDLE -> {
            }
        }
    }

    public void reset() {
        activePlayer = null;
        activeWorld = null;
        clearFlow();
    }

    /** 状态机归位并清掉按键状态，避免下一次护航误以为玩家一直按着。 */
    private void clearFlow() {
        phase = Phase.IDLE;
        chargeTicks = 0;
        airTicks = 0;
        jumped = false;
        waitTicks = 0;
        takeoffFlow = false;
        latched = false;
        sprintHeld = false;
        // 流程自己排的 jump 不能留在队列里，否则失败后还会补跳一次
        JumpInjection.clear();
        GlideFirework.getInstance().setTakeoffHeld(false);
    }

    private void beginTakeoff(MinecraftClient mc, ClientPlayerEntity player) {
        latched = false;
        takeoffFlow = false;
        // 等待期间玩家可能已经自己跳了：直接接护航，不要再灌一次 jump
        if (player.isGliding()) {
            startEscort(mc, player, true, AIR_ESCORT_TICKS);
            return;
        }
        if (!ElytraSwapper.wears(player)) {
            phase = Phase.IDLE;
            return;
        }
        // 创造模式悬停：canGlide() 的第一条就是 abilities.flying == false
        undoCreativeHover(player);
        waitTicks = 0;
        // 从这里往下是一次真正的起飞：地面起跳，或空中按 F 接管
        takeoffFlow = true;
        if (player.isOnGround()) {
            jumped = true;
            JumpInjection.request(player, 1);
            phase = Phase.JUMPING;
            return;
        }
        // 已经在空中（走下悬崖、下落中按 F、刚从载具下来）：不补跳，也不套用顶点等待
        jumped = false;
        airTicks = 0;
        phase = Phase.ASCENT;
    }

    /**
     * 展翼：本地过条件，然后照原版发 {@code START_FALL_FLYING}，并当场接上护航。
     *
     * <p>{@code checkGliding()} 就是原版 {@code tickMovement} 里用的那个判定，它顺便在本地
     * 把 {@code FALL_FLYING} flag 点上。手写包而不是等原版，是因为原版那条路径要求 jump
     * 上升沿，而本流程不再制造第二下空格。</p>
     *
     * <p>点火与展翼放在同一 tick：包按发送顺序被服务端处理，{@code START_FALL_FLYING} 先到，
     * 服务端的 {@code FireworkRocketItem#use} 读到的就是滑翔状态；护航会话与第一发火箭
     * 再由 {@code GlideFirework#onClientTick} 在同一 tick 末尾出手。展翼越早，火箭推力越早
     * 叠上去，起跳的上升速度不会被滑翔态白白吃掉。</p>
     */
    private void deploy(MinecraftClient mc, ClientPlayerEntity player, boolean keyDown, OneSwapConfig cfg) {
        if (player.isGliding()) {
            startEscort(mc, player, keyDown, AIR_ESCORT_TICKS);
            return;
        }
        if (!player.checkGliding()) {
            // 没穿鞘翅 / 在水里 / 骑乘：本地就已经不成立，不必打搅服务端
            fail(mc);
            return;
        }
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendPacket(
                    new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
        }
        startEscort(mc, player, keyDown, ticks(cfg.takeoffMinEscortMs));
    }

    /** 接上护航；{@code minEscortTicks} 是松开 F 之后还续发多少 tick。 */
    private void startEscort(MinecraftClient mc, ClientPlayerEntity player, boolean keyDown, int minEscortTicks) {
        OneSwapConfig cfg = OneSwapConfig.get();
        // 新的护航段落：把疾跑当前状态记成基线。起飞前就按着的疾跑（疾跑跳）不算一次锁定确认
        sprintHeld = mc.options.sprintKey.isPressed();
        latched = false;
        // 护航关掉时，起飞本身照做，只是不碰副手；长按模式仍要守住「松手切回」，所以流程不进 IDLE
        if (!cfg.glideBoost) {
            phase = cfg.takeoffMode == TakeoffMode.HOLD ? Phase.ESCORT : Phase.IDLE;
            return;
        }
        if (!GlideFirework.getInstance().startTakeoff(mc, player, keyDown, minEscortTicks)) {
            // 副手里没有烟花、背包里也找不到：起飞照做，只是没有护航
            if (!GlideFirework.hasFirework(player)) {
                Overlay.error(mc, "oneswap.takeoff.noFirework");
            }
            phase = cfg.takeoffMode == TakeoffMode.HOLD ? Phase.ESCORT : Phase.IDLE;
            return;
        }
        phase = Phase.ESCORT;
    }

    /**
     * 长按模式的长途飞行：滑翔中重新按一次疾跑键，把本次锁定成持续滑翔，松 F 不再切回。
     *
     * <p>只认上升沿，而且只认进入滑翔之后新按下的那一次。疾跑跳起飞时疾跑是起飞前就按着的，
     * 若按「按住即锁定」判，几乎每次疾跑跳都会顺手锁定，长按模式就名存实亡了。</p>
     */
    private void latchOnSprint(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg) {
        boolean down = mc.options.sprintKey.isPressed();
        boolean pressed = down && !sprintHeld;
        sprintHeld = down;
        if (!pressed || latched || cfg.takeoffMode != TakeoffMode.HOLD || !player.isGliding()) {
            return;
        }
        latched = true;
        Overlay.show(mc, Text.translatable("oneswap.takeoff.latched").formatted(Formatting.GREEN));
    }

    /**
     * 长按模式松手：换回胸甲，没有胸甲就把鞘翅放进背包。
     *
     * <p>{@link ElytraSwapper#unequip} 内部先让护航把副手还清再动胸甲槽，顺序和 R 完全一致。
     * 切不过去（开着界面、光标上捏着东西）就保持原样，只把状态机归位，不硬拆装备。</p>
     */
    private void releaseElytra(MinecraftClient mc) {
        ElytraSwapper.Result result = ElytraSwapper.unequip(mc);
        if (result == ElytraSwapper.Result.NO_SPACE) {
            Overlay.error(mc, "oneswap.elytra.noSpace");
        }
        clearFlow();
    }

    /** 流程失败：提示一次并把状态清干净，不留下半截的注入。 */
    private void fail(MinecraftClient mc) {
        Overlay.error(mc, "oneswap.takeoff.failed");
        clearFlow();
    }

    private void updateContext(MinecraftClient mc) {
        if (mc.player != activePlayer || mc.world != activeWorld) {
            reset();
            activePlayer = mc.player;
            activeWorld = mc.world;
        }
    }

    /**
     * 关掉创造模式的悬停，并把能力状态同步给服务端。
     *
     * <p>{@code canGlide()} 的第一条就是 {@code !abilities.flying}，悬停中永远展不了翼；
     * 注入的那一下 jump 也可能正好落在飞行开关的窗口里，把「起跳」变成「开始悬停」。</p>
     */
    private static void undoCreativeHover(ClientPlayerEntity player) {
        if (!player.getAbilities().flying) {
            return;
        }
        player.getAbilities().flying = false;
        player.sendAbilitiesUpdate();
    }

    /** 毫秒按整 tick 折算（50ms 一 tick）。 */
    private static int ticks(int millis) {
        return Math.max(0, millis / 50);
    }
}
