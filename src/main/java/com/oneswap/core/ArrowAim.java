package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

/** 预测只在逻辑刻访问世界。出手虚线保存发射方向，其余两条路径保存世界坐标。 */
public record ArrowAim(int targetId, RangedShot.Weapon weapon, double charge, double flight, AimField field,
                       boolean snap, boolean blocked,
                       List<Vec3d> releases, List<Vec3d> targetPath, List<Vec3d> projectilePath) {
    public enum Cue { DRAW, READY, RELEASE, UNCERTAIN, BLOCKED }

    public Cue cue(Vec3d look) {
        if (blocked) {
            return Cue.BLOCKED;
        }
        if (field != null && field.peak() < 0.4) {
            return Cue.UNCERTAIN;
        }
        if (charge < 1) {
            return Cue.DRAW;
        }
        return field != null && field.at(look) >= Math.max(0.4, field.peak() * 0.85)
                ? Cue.RELEASE : Cue.READY;
    }

    static ArrowAim predict(MinecraftClient mc, OneSwapConfig cfg) {
        RangedShot shot = RangedShot.equipped(mc.player);
        if (shot == null) {
            return null;
        }
        ArrowBallistics arrow = shot.projectile();
        PlayerEntity player = Targeting.acquire(mc, 96, 22);
        Vec3d look = mc.player.getRotationVector();
        List<Vec3d> trace = cfg.projectileTrail && arrow.speed() > 0 ? trace(mc, arrow, look) : List.of();
        int id = player == null ? -1 : player.getId();
        var target = player == null ? null : TargetTrack.get(mc, player);
        var solution = target == null ? null : arrow.solve(target::center);
        if (solution == null) {
            return new ArrowAim(id, shot.weapon(), shot.charge(), 0, null, true, false,
                    List.of(), List.of(), trace);
        }
        var clear = ProjectilePath.ranged(mc, player);
        boolean blocking = player.isBlocking() && player.getRotationVector().dotProduct(solution.direction()) < 0;
        AimField field = AimField.compute(shot, target, solution, blocking, clear);
        boolean noPath = field.peak() <= 0;
        boolean blocked = noPath || !arrow.clear(new ArrowBallistics.Solution(look, solution.ticks()), clear);
        List<Vec3d> releases = cfg.aimTrail && !noPath ? releases(mc, shot, target, clear) : List.of();
        List<Vec3d> movement = cfg.targetTrail ? movement(mc, target, clear) : List.of();
        return new ArrowAim(id, shot.weapon(), shot.charge(), solution.ticks(), noPath ? null : field,
                target.estimate().snap(), blocked, releases, movement, trace);
    }

    boolean blendsFrom(ArrowAim old) {
        if (old == null || old.targetId != targetId || old.weapon != weapon) {
            return false;
        }
        if (field == null || old.field == null) {
            return field == old.field && !projectilePath.isEmpty() && !old.projectilePath.isEmpty();
        }
        return !snap && field.compatible(old.field)
                && old.field.recommendation().dotProduct(field.recommendation()) > 0.995;
    }

    private static List<Vec3d> releases(MinecraftClient mc, RangedShot shot, TargetTrack.Forecast target,
                                        BiPredicate<Vec3d, Vec3d> clear) {
        var self = mc.player;
        Vec3d velocity = self.isOnGround() ? shot.carry() : self.getVelocity();
        Box box = self.getBoundingBox();
        List<Vec3d> path = new ArrayList<>();
        for (int wait = 1; wait <= TargetTrack.PREVIEW_TICKS; wait++) {
            Vec3d moved = Entity.adjustMovementForCollisions(self, velocity, box, mc.world, List.of());
            box = box.offset(moved);
            shot = shot.next(moved);
            if (!self.isOnGround() && !self.isGliding() && !self.isTouchingWater()) {
                velocity = LandingPhysics.nextVelocity(moved, self.getFinalGravity());
            }
            if (wait % 2 == 0) {
                var solution = delayed(shot, target, wait, clear);
                if (solution == null) {
                    break;
                }
                path.add(solution.direction());
            }
        }
        return List.copyOf(path);
    }

    static ArrowBallistics.Solution delayed(RangedShot shot, TargetTrack.Forecast target, int wait,
                                             BiPredicate<Vec3d, Vec3d> clear) {
        ArrowBallistics arrow = shot.projectile();
        var result = arrow.solve(tick -> target.center(wait + tick));
        return result != null && arrow.clear(result, clear) ? result : null;
    }

    private static List<Vec3d> movement(MinecraftClient mc, TargetTrack.Forecast target, BiPredicate<Vec3d, Vec3d> clear) {
        var path = new ArrayList<Vec3d>();
        for (int i = 0; i <= TargetTrack.PREVIEW_TICKS; i += 2) {
            Vec3d next = target.center(i);
            if (!clear.test(mc.player.getEyePos(), next)) {
                break;
            }
            path.add(next);
        }
        return List.copyOf(path);
    }

    private static List<Vec3d> trace(MinecraftClient mc, ArrowBallistics arrow, Vec3d look) {
        List<Vec3d> path = new ArrayList<>();
        Vec3d velocity = arrow.carry().add(look.multiply(arrow.speed()));
        Vec3d from = arrow.origin();
        for (int i = 1; i <= ArrowBallistics.MAX_TICKS; i++) {
            Vec3d to = from.add(velocity);
            if (!ProjectilePath.clear(mc, from, to, null)) {
                for (int j = 0; j < 8; j++) {
                    Vec3d mid = from.lerp(to, 0.5);
                    if (ProjectilePath.clear(mc, from, mid, null)) {
                        from = mid;
                    } else {
                        to = mid;
                    }
                }
                path.add(from);
                break;
            }
            path.add(to);
            from = to;
            velocity = ArrowBallistics.nextVelocity(velocity);
        }
        return List.copyOf(path);
    }
}
