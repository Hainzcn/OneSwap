package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.PearlBallistics.Intercept;
import com.oneswap.core.PearlBallistics.Launch;
import com.oneswap.core.PearlBallistics.Pearl;
import com.oneswap.core.PearlBallistics.Shot;
import com.oneswap.core.PearlBallistics.Target;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Vec3d;

/** 竖直和斜角共用一条投掷队列。每次延后出手都重读库存、目标及同步后的弹道。 */
public final class PearlCatch {
    private static final PearlCatch INSTANCE = new PearlCatch();
    private static final HotbarUse.Aim UP = HotbarUse.Aim.pitch(-90);
    private static final int MAX_WAIT = 10;
    private static final int SYNC_WAIT = 6;

    private enum Phase { IDLE, READY, JUMP, CHARGE }

    private Phase phase = Phase.IDLE;
    private PlayerEntity opponent;
    private PearlTracker.Flight flight;
    private int waiting;
    private int delay;

    private PearlCatch() {
    }

    public static PearlCatch getInstance() {
        return INSTANCE;
    }

    boolean active() {
        return phase != Phase.IDLE;
    }

    public void launch(MinecraftClient mc, boolean diagonal) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (mc.player == null || mc.world == null || mc.currentScreen != null
                || !(diagonal ? cfg.autoDiagonalPearl() : cfg.autoPearlCatch())) {
            return;
        }
        PlayerEntity target = diagonal ? Targeting.acquire(mc, 60, 18) : null;
        if (diagonal && target == null) {
            Overlay.error(mc, "oneswap.pearl.noTarget");
            return;
        }
        if (phase == Phase.CHARGE) {
            return;
        }
        reset();
        opponent = target;
        phase = Phase.READY;
        onClientTick(mc);
    }

    public void onClientTick(MinecraftClient mc) {
        if (phase == Phase.IDLE) {
            return;
        }
        ClientPlayerEntity player = mc.player;
        OneSwapConfig cfg = OneSwapConfig.get();
        if (player == null || mc.world == null || !player.isAlive() || player.isSpectator()
                || mc.currentScreen != null || player.isUsingItem() || mc.interactionManager == null
                || mc.interactionManager.isBreakingBlock() || player.hasVehicle() || player.isTouchingWater()
                || !(opponent == null ? cfg.autoPearlCatch() : cfg.autoDiagonalPearl())) {
            reset();
            return;
        }
        if (opponent != null && !Targeting.visible(mc, opponent, 70)) {
            stop(mc, "oneswap.pearl.noTarget");
            return;
        }
        int cooldown = HotbarUse.cooldownTicks(mc, Items.WIND_CHARGE);
        if (cooldown < 0) {
            stop(mc, "oneswap.pearl.noCharge");
        } else if (phase == Phase.CHARGE) {
            charge(mc, cfg, cooldown);
        } else {
            prepare(mc, player, cfg, cooldown);
        }
    }

    private void prepare(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg, int cooldown) {
        if (HotbarUse.cooldownTicks(mc, Items.ENDER_PEARL) < 0) {
            stop(mc, "oneswap.pearl.noPearl");
            return;
        }
        if (!HotbarUse.canUse(mc, Items.ENDER_PEARL)) {
            reset();
            return;
        }
        boolean jump = phase == Phase.READY && opponent == null && cfg.pearlCatchAutoJump
                && player.isOnGround() && !player.isGliding() && !player.isSwimming();
        HotbarUse.Aim aim = UP;
        delay = cfg.pearlCatchDelayTicks;
        if (opponent != null) {
            Launch launch = plan(mc, opponent);
            if (launch == null) {
                stop(mc, "oneswap.pearl.noPath");
                return;
            }
            delay = launch.delay();
            aim = HotbarUse.Aim.toward(launch.direction());
        }
        int wait = cooldown - delay - (jump ? 1 : 0);
        if (wait > 0) {
            if (waiting++ == 0) {
                Overlay.show(mc, Text.translatable("oneswap.pearl.chargeQueued", wait).formatted(Formatting.YELLOW));
            }
            if (waiting > MAX_WAIT) {
                reset();
            }
            return;
        }
        // 队列在 tick 末尾执行。下一次末尾读取的位移已经包含这一跳。
        if (jump) {
            JumpInjection.request(player, JumpInjection.Source.PEARL);
            phase = Phase.JUMP;
            return;
        }
        if (HotbarUse.perform(mc, Items.ENDER_PEARL, aim, HotbarUse.Return.NOW) != HotbarUse.Result.USED) {
            reset();
            return;
        }
        flight = PearlTracker.current();
        phase = Phase.CHARGE;
    }

    private void charge(MinecraftClient mc, OneSwapConfig cfg, int cooldown) {
        if (flight == null || flight != PearlTracker.current()) {
            reset();
            return;
        }
        if (flight.elapsed() < delay) {
            return;
        }
        if (flight.elapsed() > delay + SYNC_WAIT) {
            stop(mc, "oneswap.pearl.noPath");
            return;
        }
        if (cooldown > 0 || flight.entity() == null || !HotbarUse.canUse(mc, Items.WIND_CHARGE)) {
            return;
        }
        Intercept solution = solve(mc, flight, opponent, opponent != null || cfg.pearlCatchAimTrack);
        if (solution == null) {
            return;
        }
        reset();
        HotbarUse.perform(mc, Items.WIND_CHARGE, HotbarUse.Aim.toward(solution.direction()), HotbarUse.Return.TIMED);
    }

    static Launch plan(MinecraftClient mc, PlayerEntity target) {
        Shot shot = shot(mc.player);
        Launch launch = PearlBallistics.plan(shot, !mc.player.isOnGround(), target(target));
        if (launch == null) {
            return null;
        }
        int ticks = launch.delay() + launch.intercept().flightTicks();
        if (!ProjectilePath.pearlClear(mc, shot.launch(launch.direction()), ticks, null)) {
            return null;
        }
        Shot wind = shot;
        for (int i = 0; i < launch.delay(); i++) {
            wind = wind.next(!mc.player.isOnGround());
        }
        Vec3d end = wind.windPosition(launch.intercept().direction(), launch.intercept().flightTicks());
        return ProjectilePath.clear(mc, wind.eye(), end, null) ? launch : null;
    }

    static Intercept solve(MinecraftClient mc, PearlTracker.Flight flight, PlayerEntity target, boolean track) {
        Pearl pearl = flight.estimate();
        if (pearl == null) {
            return null;
        }
        Shot shot = shot(mc.player);
        Intercept solution;
        if (track) {
            solution = PearlBallistics.intercept(shot, pearl, target == null ? null : target(target));
        } else {
            Vec3d up = new Vec3d(0, 1, 0);
            int ticks = PearlBallistics.firstHit(pearl, shot, up, 40);
            solution = ticks <= 0 ? null : new Intercept(up, pearl.advance(ticks).position(), ticks, 1);
        }
        if (solution == null || !ProjectilePath.pearlClear(mc, pearl, solution.flightTicks(), flight.entity())) {
            return null;
        }
        Vec3d end = shot.windPosition(solution.direction(), solution.flightTicks());
        return ProjectilePath.clear(mc, shot.eye(), end, flight.entity()) ? solution : null;
    }

    private static Shot shot(ClientPlayerEntity player) {
        return new Shot(player.getEyePos(), Targeting.carry(player));
    }

    private static Target target(PlayerEntity target) {
        return new Target(target.getEntityPos(), Targeting.lead(target), OneSwapConfig.get().diagonalHeight);
    }

    private void stop(MinecraftClient mc, String message) {
        reset();
        Overlay.error(mc, message);
    }

    public void reset() {
        JumpInjection.cancel(JumpInjection.Source.PEARL);
        phase = Phase.IDLE;
        opponent = null;
        flight = null;
        waiting = 0;
        delay = 0;
    }
}
