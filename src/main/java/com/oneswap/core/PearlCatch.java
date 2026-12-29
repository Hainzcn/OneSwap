package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashSet;
import java.util.Set;

/** 按配置编排起跳、珍珠与风弹投掷，仅在交互期间使用计算得到的朝向。 */
public final class PearlCatch {
    private static final PearlCatch INSTANCE = new PearlCatch();

    /**
     * 竖直向上。原版朝向换算为 {@code y = -sin(pitch)}，-90° 才是正上方；风弹一键投掷的
     * 自动角度用的是向下那一段，两者的符号不能共用。
     */
    private static final QuickThrow.Aim STRAIGHT_UP = QuickThrow.Aim.pitch(-90.0f);

    private static final int MAX_SYNC_WAIT = 6;

    /**
     * 继承位移的上限。
     *
     * <p>滑翔极速约 3 格/tick，留一点余量。再大就是传送、击退这类状态跳变，那时服务端与客户端的
     * 位置已经对不上，按上限截断比让整条瞄准线飞出去更稳妥。</p>
     */
    private static final double MAX_CARRY = 4.0;

    /**
     * 起跳后到珍珠出手要等几 tick。
     *
     * <p>按键在 tick 末尾采样，这一 tick 请求的 jump 要到下一 tick 的 {@code tickMovement}
     * 才被点亮，位移也才产生；而交互包只能继承到「上一个已完成 tick」的位移。所以要在
     * 起跳那一 tick 结束之后再抛，即按下 Z 之后数两 tick。早一 tick 就白跳了——珍珠拿到的
     * 还是起跳前的速度。</p>
     */
    private static final int JUMP_TO_PEARL_TICKS = 2;

    /**
     * 等待风弹冷却的最长重试次数。
     *
     * <p>原版风弹冷却 10 tick，正常情况下必然在此之内结束。超过说明冷却被反复刷新
     * （例如出手前又投了风弹），此时放弃这次请求，不把状态无限挂起。</p>
     */
    private static final int MAX_CHARGE_WAIT = 10;

    /** 队列的阶段。{@link #countdown} 只在当前阶段内有意义。 */
    private enum Phase {
        /** 没有排队。 */
        IDLE,
        /** 等风弹冷却降到阈值再起手，珍珠尚未抛出。 */
        WAIT_CHARGE,
        /** 起跳后等珍珠出手。 */
        JUMP,
        /** 珍珠已出手，等风弹出手。 */
        CHARGE
    }

    /**
     * 起手的两个未知量：要不要起跳，以及按当前冷却算来还要等几 tick。
     *
     * <p>{@code waitTicks > 0} 表示现在起手会让风弹错过冷却，应当排队。</p>
     */
    private record Ready(boolean jump, int waitTicks) {
    }

    private Phase phase = Phase.IDLE;
    /** 排队所属的玩家；为 null 表示没有排队。 */
    private ClientPlayerEntity target;
    /** 到下一个动作还剩几 tick；1 表示下一 tick 到期。 */
    private int countdown;
    /** 还能为同步珍珠等几 tick。 */
    private int syncWait;
    /** 风弹冷却未结束时还能顺延几 tick；抛珍珠时重置。 */
    private int chargeWait;
    private int clientTick;
    private int pearlThrowTick;
    private final Set<Integer> existingPearls = new HashSet<>();
    /** 上一 tick 开始时的玩家位置，用来还原服务端手里那份「本 tick 位移」。 */
    private Vec3d lastStartPos;
    /** 这一 tick 风弹会继承的玩家位移；每 tick 头部刷新。 */
    private Vec3d carry = Vec3d.ZERO;

    private PearlCatch() {
    }

    public static PearlCatch getInstance() {
        return INSTANCE;
    }

    /**
     * 按下边沿：风弹可用就立即起手，尚在冷却中则排队到冷却末尾再起手。
     *
     * <p>冷却窗口内按下不执行任何投掷，队列在每 tick 头部重估；期间再次按下以最新一次请求
     * 为准。风弹的冷却由原版 {@code use_cooldown} 施加，与是哪一次投掷（C、Z 或手动右键）
     * 无关，所以这里只看物品自身的冷却，不看谁触发了它。</p>
     */
    public void launch(MinecraftClient mc) {
        cancel();
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.autoPearlCatch()) {
            return;
        }
        ClientPlayerEntity player = mc.player;
        if (player == null) {
            return;
        }
        if (QuickThrow.cooldownTicks(mc, QuickThrow.WIND_CHARGE) < 0) {
            Overlay.error(mc, "oneswap.pearl.noCharge");
            cancel();
            return;
        }
        Ready ready = ready(mc, player);
        if (ready.waitTicks() > 0) {
            target = player;
            phase = Phase.WAIT_CHARGE;
            chargeWait = MAX_CHARGE_WAIT;
            Overlay.show(mc, Text.translatable("oneswap.pearl.chargeQueued", ready.waitTicks())
                    .formatted(Formatting.YELLOW));
            return;
        }
        start(mc, player, ready.jump());
    }

    /**
     * 每 tick 头部推进队列，同时刷新风弹要继承的那份玩家位移。
     *
     * <p>采样必须每 tick 都做，不能只在有排队时做：风弹继承的是服务端手里那份「上一个移动包里的
     * 每 tick 位移」，而风弹在 tick 头部就发出去了，服务端此时还没收到本 tick 的移动包。
     * 所以能继承到的正好是上一 tick 的位移，用相邻两次 tick 头部的坐标差还原即可。</p>
     */
    public void onClientTick(MinecraftClient mc) {
        clientTick++;
        ClientPlayerEntity player = mc.player;
        if (player == null) {
            lastStartPos = null;
            carry = Vec3d.ZERO;
            cancel();
            return;
        }
        Vec3d start = player.getEntityPos();
        carry = lastStartPos == null ? Vec3d.ZERO : carryOf(player, start.subtract(lastStartPos));
        lastStartPos = start;

        if (phase != Phase.IDLE && !stillPending(mc, player)) {
            cancel();
            return;
        }
        switch (phase) {
            case IDLE -> {
            }
            case WAIT_CHARGE -> advanceWaitCharge(mc, player);
            case JUMP -> advanceJump(mc);
            case CHARGE -> advanceCharge(mc, player);
        }
    }

    /** 断线、换世界、死亡：排队作废。 */
    public void reset() {
        cancel();
        lastStartPos = null;
        carry = Vec3d.ZERO;
    }

    /**
     * 排队是否仍然成立。
     *
     * <p>目标换人、换世界、死亡，或功能在排队期间被关掉，队列一律作废：不该还有一发在飞。</p>
     */
    private boolean stillPending(MinecraftClient mc, ClientPlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        return player == target && mc.world != null && player.isAlive() && cfg.autoPearlCatch()
                && mc.currentScreen == null && !player.isUsingItem()
                && QuickThrow.cooldownTicks(mc, QuickThrow.WIND_CHARGE) >= 0;
    }

    /**
     * 现在起手的话，要不要跳、风弹冷却还剩多少。
     *
     * <p>起跳只在地面上、且没有被水、鞘翅、坐骑接管时才有意义：珍珠会把起跳那一 tick 的位移
     * 整份继承下来（原版 {@code setVelocity} 末尾加 {@code shooter.getMovement()}），竖直初速
     * 因此从 1.5 变成 1.83 左右，顶点抬高十来格。先确认这一发确实发得出去，才值得跳。</p>
     *
     * <p>阈值按「启动到风弹出手」的 tick 数算：起跳路径要先让过起跳位移的两 tick。按键采样在
     * tick 末尾，冷却计数这一 tick 已经先递增过，而队列在 tick 头部重估时尚未递增，所以这条
     * 估算在排队路径上会比真正出手时保守一 tick。保守只让队列晚一步起手；真正的出手时机由
     * 抛风弹前的冷却复查决定，两者是分开的两件事。</p>
     */
    private static Ready ready(MinecraftClient mc, ClientPlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        boolean jump = cfg.pearlCatchAutoJump && canJump(player) && QuickThrow.canThrow(mc, QuickThrow.ENDER_PEARL);
        int lead = Math.max(1, cfg.pearlCatchDelayTicks) + (jump ? JUMP_TO_PEARL_TICKS : 0);
        return new Ready(jump, QuickThrow.cooldownTicks(mc, QuickThrow.WIND_CHARGE) - lead);
    }

    /** 起跳只在地面上、且没有被水、鞘翅、坐骑接管时才有意义。 */
    private static boolean canJump(ClientPlayerEntity player) {
        return player.isOnGround() && !player.isGliding() && !player.hasVehicle()
                && !player.isTouchingWater() && !player.isSwimming();
    }

    /** 起手：要跳就先点亮跳跃并把珍珠排到两 tick 后，否则这一 tick 就抛珍珠。 */
    private void start(MinecraftClient mc, ClientPlayerEntity player, boolean jump) {
        target = player;
        if (!jump) {
            throwPearl(mc);
            return;
        }
        JumpInjection.request(player, JumpInjection.Source.PEARL);
        phase = Phase.JUMP;
        countdown = JUMP_TO_PEARL_TICKS;
    }

    /** 冷却降到阈值后重新估一次起手条件：这段时间里可能落地，也可能已经离地。 */
    private void advanceWaitCharge(MinecraftClient mc, ClientPlayerEntity player) {
        Ready ready = ready(mc, player);
        if (ready.waitTicks() > 0) {
            if (--chargeWait <= 0) {
                cancel();
            }
            return;
        }
        start(mc, player, ready.jump());
    }

    private void advanceJump(MinecraftClient mc) {
        if (--countdown > 0) {
            return;
        }
        // 起跳那一 tick 的位移已经体现在 carry 里，服务端手里的 movement 也是它
        throwPearl(mc);
    }

    /**
     * 珍珠已出手：按间隔抛风弹。
     *
     * <p>队列只负责挑一个起点，真正能不能出手看这一刻：冷却尚未结束就顺延一 tick，珍珠还没
     * 同步进客户端世界也顺延一 tick。重试时重新解相遇点，珍珠在这一 tick 里上升的高度会被
     * 算进去。</p>
     */
    private void advanceCharge(MinecraftClient mc, ClientPlayerEntity player) {
        if (--countdown > 0) {
            return;
        }
        if (QuickThrow.cooldownTicks(mc, QuickThrow.WIND_CHARGE) > 0) {
            if (--chargeWait <= 0) {
                cancel();
                return;
            }
            countdown = 1;
            return;
        }

        boolean track = OneSwapConfig.get().pearlCatchAimTrack;
        QuickThrow.Aim aim = track ? aimAtPearl(mc, player) : null;
        if (aim == null) {
            // 没开漂移补偿就不必等珍珠；开了就得等它进世界，等不到才退回竖直向上
            if (track && --syncWait > 0) {
                countdown = 1;
                return;
            }
            aim = STRAIGHT_UP;
        }
        cancel();
        if (QuickThrow.perform(mc, QuickThrow.WIND_CHARGE, aim, QuickThrow.Return.TIMED) == QuickThrow.Result.NO_ITEM) {
            Overlay.error(mc, "oneswap.pearl.noCharge");
        }
    }

    /** 抛珍珠；成功才排队风弹，失败清掉整条队列。 */
    private void throwPearl(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        QuickThrow.Result result = QuickThrow.perform(mc, QuickThrow.ENDER_PEARL, STRAIGHT_UP, QuickThrow.Return.NOW);
        if (result != QuickThrow.Result.THROWN) {
            if (result == QuickThrow.Result.NO_ITEM) {
                Overlay.error(mc, "oneswap.pearl.noPearl");
            }
            cancel();
            return;
        }
        for (Entity entity : mc.world.getEntities()) {
            if (entity instanceof EnderPearlEntity) {
                existingPearls.add(entity.getId());
            }
        }
        pearlThrowTick = clientTick;
        target = player;
        phase = Phase.CHARGE;
        countdown = Math.max(1, OneSwapConfig.get().pearlCatchDelayTicks);
        syncWait = MAX_SYNC_WAIT;
        chargeWait = MAX_CHARGE_WAIT;
    }

    private void cancel() {
        JumpInjection.cancel(JumpInjection.Source.PEARL);
        phase = Phase.IDLE;
        target = null;
        countdown = 0;
        syncWait = 0;
        chargeWait = 0;
        existingPearls.clear();
    }

    private QuickThrow.Aim aimAtPearl(MinecraftClient mc, ClientPlayerEntity player) {
        int elapsed = clientTick - pearlThrowTick;
        EnderPearlEntity pearl = findPearl(mc, player, elapsed);
        if (pearl == null) {
            return null;
        }

        Vec3d direction = PearlCatchAim.direction(player.getEyePos(), carry, pearl.getEntityPos(),
                pearl.getVelocity(), pearl.age, elapsed);
        double horizontal = Math.hypot(direction.x, direction.z);
        float yaw = (float) -Math.toDegrees(Math.atan2(direction.x, direction.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(direction.y, horizontal));
        return new QuickThrow.Aim(MathHelper.wrapDegrees(yaw), MathHelper.clamp(pitch, -90.0f, 90.0f));
    }

    /**
     * 风弹会继承的那份玩家位移。
     *
     * <p>原版 {@code setVelocity(Entity, ...)} 算完方向和速度后直接加上 {@code shooter.getMovement()}，
     * 而 {@code ServerPlayerEntity.getMovement()} 返回的是最近一个移动包里的每 tick 位移（不是
     * velocity 字段），并且射手贴地时这一段里的 Y 被强制清零。三条都要照抄，否则滑翔时竖直方向
     * 会多算一份。</p>
     */
    private static Vec3d carryOf(ClientPlayerEntity player, Vec3d movement) {
        Vec3d carry = player.isOnGround() ? new Vec3d(movement.x, 0.0, movement.z) : movement;
        double length = carry.length();
        if (length > MAX_CARRY) {
            return carry.multiply(MAX_CARRY / length);
        }
        return carry;
    }

    /**
     * 找本次抛出的那颗珍珠。
     *
     * <p>出手那一刻的快照排除更早的珍珠；年龄上限再挡一次年龄明显大于本次投掷时刻的珍珠，
     * 覆盖快照之后才同步到客户端的旧珍珠。同一玩家连投两颗时两者年龄只差一两 tick，
     * 只能靠快照分辨。</p>
     */
    private EnderPearlEntity findPearl(MinecraftClient mc, ClientPlayerEntity player, int elapsed) {
        EnderPearlEntity youngest = null;
        for (Entity entity : mc.world.getEntities()) {
            if (entity instanceof EnderPearlEntity pearl && pearl.getOwner() == player
                    && !existingPearls.contains(pearl.getId()) && pearl.age <= elapsed + 1
                    && (youngest == null || pearl.age < youngest.age)) {
                youngest = pearl;
            }
        }
        return youngest;
    }
}
