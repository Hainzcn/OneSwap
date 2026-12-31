package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.function.Predicate;

/** 两个足迹分别对应保持当前运动和本刻执行一次动作。只在连续、等高的着陆面之间插值。 */
public record AirLanding(Mark course, Mark action, Vec3d nextFeet, Vec3d nextVelocity, Vec3d look) {
    enum Kind { GLIDE, FALL, FOLD, LUNGE }

    public record Mark(Kind kind, Vec3d feet, Vec3d from, double width, int ticks, Vec3d impulse) {
        public Vec3d center(float progress) {
            return from.lerp(feet, progress);
        }
    }

    static AirLanding predict(MinecraftClient mc, OneSwapConfig cfg, CombatScene previous) {
        var player = mc.player;
        boolean gliding = player.isGliding();
        if ((!cfg.airLanding && (!cfg.lungePreview || gliding)) || player.isOnGround()
                || !PlayerPath.canFall(player)) return null;
        var path = PlayerPath.of(mc);
        var first = path.at(0);
        var look = player.getRotationVector();
        var prior = previous != null && previous.tick() == player.age - 1 ? previous.landing() : null;
        if (prior != null && !prior.continues(first, look)) prior = null;
        Mark course = cfg.airLanding ? mark(mc, gliding ? Kind.GLIDE : Kind.FALL, path, Vec3d.ZERO,
                prior == null ? null : prior.course) : null;
        Mark action = null;
        var old = prior == null ? null : prior.action;
        if (gliding) {
            action = mark(mc, Kind.FOLD, path.folded(mc, 0), Vec3d.ZERO, old);
        } else if (cfg.lungePreview) {
            var impulse = SwapController.getInstance().lungeImpulse(mc, cfg);
            if (impulse != null) action = mark(mc, Kind.LUNGE, path.impulse(impulse), impulse, old);
        }
        if (course == null && action == null) return null;
        var next = path.at(1);
        return new AirLanding(course, action, next.feet(), next.velocity(), look);
    }

    boolean continues(PlayerPath.Frame first, Vec3d direction) {
        return nextFeet.squaredDistanceTo(first.feet()) < 0.25
                && nextVelocity.squaredDistanceTo(first.velocity()) < 0.04 && look.dotProduct(direction) > 0.96;
    }

    private static Mark mark(MinecraftClient mc, Kind kind, PlayerPath path, Vec3d impulse, Mark old) {
        if (path == null) return null;
        var landing = path.landing(PlayerPath.HORIZON);
        if (landing == null || landing.drop() > TargetScan.RANGE) return null;
        var point = landing.feet().add(0, 0.025, 0);
        if (!Targeting.open(mc, mc.player.getEyePos(), point)) return null;
        return mark(kind, point, path.at(0).body().getLengthX(), landing.tick(), impulse, old,
                p -> supported(mc, p));
    }

    static Mark mark(Kind kind, Vec3d point, double width, int ticks, Vec3d impulse, Mark old,
                     Predicate<Vec3d> supported) {
        boolean same = old != null && kind == old.kind && Math.abs(old.ticks - ticks) <= 2
                && old.impulse.squaredDistanceTo(impulse) < 0.04 && Math.abs(old.feet.y - point.y) < 1e-4
                && old.feet.squaredDistanceTo(point) <= 9;
        if (same) {
            int steps = (int) Math.ceil(old.feet.distanceTo(point) * 4);
            for (int i = 0; i <= steps && steps > 0; i++) {
                if (!supported.test(old.feet.lerp(point, (double) i / steps))) {
                    same = false;
                    break;
                }
            }
        }
        return new Mark(kind, point, same ? old.feet : point, width, ticks, impulse);
    }

    private static boolean supported(MinecraftClient mc, Vec3d point) {
        var hit = mc.world.raycast(new RaycastContext(point, point.add(0, -0.05, 0),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.ANY, mc.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getSide() == Direction.UP
                && Math.abs(hit.getPos().y + 0.025 - point.y) < 1e-4
                && mc.world.getFluidState(hit.getBlockPos()).isEmpty();
    }
}
