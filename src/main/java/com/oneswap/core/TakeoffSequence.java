package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;

/**
 * F 键起飞流程：穿鞘翅 → 起跳 → 到顶点展翼 → 烟花护航。
 *
 * <p>点按只穿鞘翅，长按才起跳，区别全在收尾。起跳不自己写速度，而是往 {@code PlayerInput}
 * 注入一 tick 的 jump，交给原版跳跃逻辑；展翼等到竖直速度转负（跳跃顶点），再按原版路径发
 * {@code START_FALL_FLYING}。各阶段时长与取舍见 {@code docs/fireworks.md}。</p>
 */
public final class TakeoffSequence {
    private static final TakeoffSequence INSTANCE = new TakeoffSequence();

    /** 等顶点等不到时的兜底：跳跃强化再高，1 秒也够；浮空/被粘住则按失败处理。 */
    private static final int DEPLOY_TIMEOUT_TICKS = 20;
    /** 等服务端确认滑翔的上限；本地点亮 flag 后通常 1 tick 内就成立，余量留给高延迟。 */
    private static final int GLIDE_WAIT_TICKS = 12;
    /** 注入没被消费（mixin 未生效、玩家卡在界面里）时的兜底 tick 数。 */
    private static final int JUMP_GUARD_TICKS = 2;
    /** 已经在滑翔时按 F 的最短护航：够打出按下那一下的一发，松手立刻还副手。 */
    private static final int AIR_ESCORT_TICKS = 2;

    private enum Phase {
        IDLE, CHARGING, JUMPING, ASCENT, GLIDE_WAIT, ESCORT
    }

    private ClientPlayerEntity activePlayer;
    private ClientWorld activeWorld;
    private Phase phase = Phase.IDLE;
    private int chargeTicks;
    /** 还要点亮几 tick 的 jump；起跳只需要一 tick。 */
    private int jumpTicks;
    /** 起跳后的第几 tick（起跳那一下记 1），用于判「还不该展翼」与「已经到顶点」。 */
    private int airTicks;
    /** 本流程是否包含自己注入的起跳；false 表示从空中接管。 */
    private boolean jumped;
    private int waitTicks;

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

    /** 松开边沿：只终止还在等待的那一段；已经起飞的部分照常完成。 */
    public void onRelease(MinecraftClient mc) {
        if (phase == Phase.CHARGING) {
            phase = Phase.IDLE;
        }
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
                // 竖直速度转负就是顶点。自己起跳的那一段必须等到顶点，配置的延时只是下限；
                // 从空中接管的没有上升段要保，速度一向下就展翼
                boolean atApex = player.getVelocity().y <= 0.0;
                if ((atApex && (!jumped || airTicks >= Math.max(1, ticks(cfg.takeoffDeployMs))))
                        || airTicks >= DEPLOY_TIMEOUT_TICKS) {
                    deploy(mc, player, keyDown);
                }
            }
            case GLIDE_WAIT -> {
                if (player.isGliding()) {
                    startEscort(mc, player, keyDown, ticks(cfg.takeoffMinEscortMs));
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

    /** 供 mixin 调用：这一 tick 要不要把 {@code PlayerInput.jump} 点亮。整条流程只点亮一次。 */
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
        clearFlow();
    }

    /** 状态机归位并清掉按键状态，避免下一次护航误以为玩家一直按着。 */
    private void clearFlow() {
        phase = Phase.IDLE;
        chargeTicks = 0;
        jumpTicks = 0;
        airTicks = 0;
        jumped = false;
        waitTicks = 0;
        GlideFirework.getInstance().setTakeoffHeld(false);
    }

    private void beginTakeoff(MinecraftClient mc, ClientPlayerEntity player) {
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
        if (player.isOnGround()) {
            jumped = true;
            jumpTicks = 1;
            phase = Phase.JUMPING;
            return;
        }
        // 已经在空中（走下悬崖、下落中按 F、刚从载具下来）：不补跳，也不套用顶点等待
        jumped = false;
        airTicks = 0;
        phase = Phase.ASCENT;
    }

    /**
     * 顶点展翼：本地过条件，然后照原版发 {@code START_FALL_FLYING}。
     *
     * <p>{@code checkGliding()} 就是原版 {@code tickMovement} 里用的那个判定，它顺便在本地
     * 把 {@code FALL_FLYING} flag 点上。手写包而不是等原版，是因为原版那条路径要求 jump
     * 上升沿，而本流程不再制造第二下空格。</p>
     */
    private void deploy(MinecraftClient mc, ClientPlayerEntity player, boolean keyDown) {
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
        waitTicks = 0;
        phase = Phase.GLIDE_WAIT;
    }

    /** 接上护航；{@code minEscortTicks} 是松开 F 之后还续发多少 tick。 */
    private void startEscort(MinecraftClient mc, ClientPlayerEntity player, boolean keyDown, int minEscortTicks) {
        // 护航关掉时，起飞本身照做，只是不碰副手
        if (!OneSwapConfig.get().glideBoost) {
            phase = Phase.IDLE;
            return;
        }
        if (!GlideFirework.getInstance().startTakeoff(mc, player, keyDown, minEscortTicks)) {
            // 副手里没有烟花、背包里也找不到：起飞照做，只是没有护航
            if (!GlideFirework.hasFirework(player)) {
                Overlay.error(mc, "oneswap.takeoff.noFirework");
            }
            phase = Phase.IDLE;
            return;
        }
        phase = Phase.ESCORT;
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
