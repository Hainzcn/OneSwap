package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.PearlBallistics.Charge;
import com.oneswap.core.PearlBallistics.Intercept;
import com.oneswap.core.PearlBallistics.Launch;
import com.oneswap.core.PearlBallistics.Pearl;
import com.oneswap.core.PearlBallistics.Shot;
import com.oneswap.core.PearlBallistics.Target;
import com.oneswap.core.PearlBallistics.Window;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

/** 将当前世界观测映射为弹道输入并核查碰撞，不调用任何交互。 */
final class PearlAim {
    private PearlAim() {
    }

    static Launch plan(MinecraftClient mc, Target target) {
        Shot shot = shot(mc.player, 0);
        Launch launch = PearlBallistics.plan(shot, !mc.player.isOnGround(), target);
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

    static Charge solve(MinecraftClient mc, PearlTracker.Flight flight, Target target, Window window, boolean track) {
        Pearl estimate = flight.estimate();
        if (estimate == null) {
            return null;
        }
        Charge charge = window.find(shot(mc.player, 0), !mc.player.isOnGround(), estimate,
                target, track);
        if (charge == null) {
            return null;
        }
        Intercept solution = charge.intercept();
        if (!ProjectilePath.pearlClear(mc, estimate, charge.waitTicks() + solution.flightTicks(), flight.entity())) {
            return null;
        }
        Vec3d end = charge.shooter().windPosition(solution.direction(), solution.flightTicks());
        return ProjectilePath.clear(mc, charge.shooter().eye(), end, flight.entity()) ? charge : null;
    }

    private static Shot shot(ClientPlayerEntity player, int wait) {
        Shot shot = new Shot(player.getEyePos(), Targeting.carry(player));
        for (int i = 0; i < wait; i++) {
            shot = shot.next(!player.isOnGround());
        }
        return shot;
    }

    static Target targetOf(PlayerEntity player) {
        if (player == null) {
            return null;
        }
        return new Target(player.getEntityPos(), Targeting.lead(player), OneSwapConfig.get().diagonalHeight);
    }
}
