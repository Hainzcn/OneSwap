package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.PearlBallistics.Intercept;
import com.oneswap.core.PearlBallistics.Launch;
import com.oneswap.core.PearlBallistics.Pearl;
import com.oneswap.core.PearlBallistics.Shot;
import com.oneswap.core.PearlBallistics.Target;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

/** 将当前世界观测映射为弹道输入并核查碰撞，不调用任何交互。 */
final class PearlAim {
    private PearlAim() {
    }

    static Launch plan(MinecraftClient mc, PlayerEntity target) {
        Shot shot = shot(mc.player, 0);
        Launch launch = PearlBallistics.plan(shot, !mc.player.isOnGround(), targetAt(target, 0));
        if (launch == null) {
            return null;
        }
        int ticks = launch.delay() + launch.intercept().flightTicks();
        if (!ProjectilePath.pearlClear(mc, shot.launch(launch.direction()), ticks, null)) {
            return null;
        }
        Shot wind = shot(mc.player, launch.delay());
        Vec3d end = wind.windPosition(launch.intercept().direction(), launch.intercept().flightTicks());
        return ProjectilePath.clear(mc, wind.eye(), end, null) ? launch : null;
    }

    static Intercept solve(MinecraftClient mc, PearlTracker.Flight flight, PlayerEntity target, int wait, boolean track) {
        Pearl estimate = flight.estimate();
        if (estimate == null) {
            return null;
        }
        Pearl pearl = estimate.advance(wait);
        Shot shot = shot(mc.player, wait);
        Intercept solution;
        if (track) {
            solution = PearlBallistics.intercept(shot, pearl, target == null ? null : targetAt(target, wait));
        } else {
            Vec3d up = new Vec3d(0, 1, 0);
            int ticks = PearlBallistics.firstHit(pearl, shot, up, 40);
            solution = ticks <= 0 ? null : new Intercept(up, pearl.advance(ticks).position(), ticks, 1);
        }
        if (solution == null || !ProjectilePath.pearlClear(mc, estimate, wait + solution.flightTicks(), flight.entity())) {
            return null;
        }
        Vec3d end = shot.windPosition(solution.direction(), solution.flightTicks());
        return ProjectilePath.clear(mc, shot.eye(), end, flight.entity()) ? solution : null;
    }

    private static Shot shot(ClientPlayerEntity player, int wait) {
        Shot shot = new Shot(player.getEyePos(), Targeting.carry(player));
        for (int i = 0; i < wait; i++) {
            shot = shot.next(!player.isOnGround());
        }
        return shot;
    }

    private static Target targetAt(PlayerEntity player, int wait) {
        Target target = new Target(player.getEntityPos(), Targeting.lead(player), OneSwapConfig.get().diagonalHeight);
        return new Target(target.after(wait), target.velocity(), target.height());
    }
}
