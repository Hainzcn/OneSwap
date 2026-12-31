package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.function.Predicate;

/** 只反映当前运动。姿态变化、实际速度突变或着陆面不连续时从新落点开始绘制。 */
public record AirLanding(Vec3d feet, Vec3d from, double width, int ticks, boolean gliding,
                         Vec3d nextFeet, Vec3d nextVelocity, Vec3d look) {
    public Vec3d center(float progress) {
        return from.lerp(feet, progress);
    }

    static boolean eligible(boolean gliding, double fallDistance) {
        return gliding || fallDistance > 1.5;
    }

    static AirLanding predict(MinecraftClient mc, OneSwapConfig cfg, CombatScene previous) {
        var player = mc.player;
        boolean gliding = player.isGliding();
        if (!cfg.airLanding || player.isOnGround() || !eligible(gliding, player.fallDistance)
                || !PlayerPath.canFall(player)) return null;
        var prior = previous != null && previous.tick() == player.age - 1 ? previous.landing() : null;
        return project(PlayerPath.of(mc), gliding, player.getRotationVector(), prior,
                point -> Targeting.open(mc, player.getEyePos(), point), point -> supported(mc, point));
    }

    static AirLanding project(PlayerPath path, boolean gliding, Vec3d look, AirLanding prior,
                              Predicate<Vec3d> visible, Predicate<Vec3d> supported) {
        var landing = path.landing(PlayerPath.HORIZON);
        if (landing == null || landing.drop() > TargetScan.RANGE) return null;
        var point = landing.feet().add(0, 0.025, 0);
        if (!visible.test(point)) return null;
        var first = path.at(0);
        var next = path.at(1);
        boolean blend = prior != null && prior.gliding == gliding && Math.abs(prior.ticks - landing.tick()) <= 2
                && prior.nextFeet.squaredDistanceTo(first.feet()) < 0.25
                && prior.nextVelocity.squaredDistanceTo(first.velocity()) < 0.04
                && prior.look.dotProduct(look) > 0.96 && prior.connected(point, supported);
        return new AirLanding(point, blend ? prior.feet : point, first.body().getLengthX(), landing.tick(),
                gliding, next.feet(), next.velocity(), look);
    }

    private boolean connected(Vec3d point, Predicate<Vec3d> supported) {
        if (Math.abs(feet.y - point.y) >= 1e-4 || feet.squaredDistanceTo(point) > 9) return false;
        int steps = (int) Math.ceil(feet.distanceTo(point) * 4);
        for (int i = 0; i <= steps && steps > 0; i++) {
            if (!supported.test(feet.lerp(point, (double) i / steps))) return false;
        }
        return true;
    }

    private static boolean supported(MinecraftClient mc, Vec3d point) {
        var hit = mc.world.raycast(new RaycastContext(point, point.add(0, -0.05, 0),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.ANY, mc.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getSide() == Direction.UP
                && Math.abs(hit.getPos().y + 0.025 - point.y) < 1e-4
                && mc.world.getFluidState(hit.getBlockPos()).isEmpty();
    }
}
