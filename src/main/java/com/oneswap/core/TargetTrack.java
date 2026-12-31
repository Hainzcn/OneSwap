package com.oneswap.core;

import com.oneswap.mixin.LivingEntityAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.Flutterer;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** 同一实体每逻辑刻只有一份预测，渲染帧不参与观测。失去目标后不在后台继续跟踪。 */
final class TargetTrack {
    static final int PREVIEW_TICKS = 10;
    private static final Map<LivingEntity, TargetTrack> ACTIVE = new IdentityHashMap<>();
    private final MotionFilter filter;
    private int tick = Integer.MIN_VALUE;
    private MotionFilter.Estimate estimate;
    private double gravity;
    private Forecast forecast;

    private TargetTrack(LivingEntity target) {
        filter = new MotionFilter(target.getType().getTrackTickInterval());
    }

    record Forecast(MotionFilter.Estimate estimate, Vec3d[] feet, double width, double height, boolean airborne) {
        Vec3d center(int time) {
            return feet[time].add(0, height / 2, 0);
        }

        Vec3d centerAt(double time) {
            int t = (int) time;
            return center(t).lerp(center(t + 1), time - t);
        }
    }

    static void begin(int tick) {
        ACTIVE.values().removeIf(track -> tick - track.tick > 1 || tick < track.tick);
    }

    static void clear() {
        ACTIVE.clear();
    }

    static Forecast current(Entity entity, int tick) {
        var track = ACTIVE.get(entity);
        return track != null && track.tick == tick ? track.forecast : null;
    }

    private static TargetTrack observe(MinecraftClient mc, LivingEntity target) {
        TargetTrack track = ACTIVE.computeIfAbsent(target, TargetTrack::new);
        int now = mc.player.age;
        if (now != track.tick) {
            track.tick = now;
            var interpolation = target.getInterpolator();
            Vec3d sample = interpolation == null ? target.getEntityPos() : interpolation.getLerpedPos();
            boolean grounded = target.isOnGround();
            boolean flying = !grounded && autonomous(target);
            boolean freeFall = !grounded && !flying && !target.isGliding() && !target.isTouchingWater()
                    && !target.hasVehicle() && !target.isClimbing() && !target.isInLava()
                    && !target.hasStatusEffect(StatusEffects.LEVITATION);
            track.gravity = freeFall ? target.getFinalGravity() : 0;
            var entry = mc.player.networkHandler.getPlayerListEntry(mc.player.getUuid());
            double delay = entry == null ? 0 : Math.clamp(entry.getLatency() / 100.0, 0, 4);
            Vec3d movement = Targeting.movement(target);
            track.estimate = (flying ? track.filter.flight(now, sample, movement)
                    : track.filter.observe(now, sample, movement, grounded, track.gravity)).withDelay(delay);
            track.forecast = null;
        }
        return track;
    }

    private static boolean autonomous(LivingEntity e) {
        var type = e.getType();
        return e.hasNoGravity() || e instanceof Flutterer f && f.isInAir()
                || e instanceof PlayerEntity p && p.getAbilities().flying
                || type == EntityType.PHANTOM || type == EntityType.GHAST || type == EntityType.HAPPY_GHAST
                || type == EntityType.VEX || type == EntityType.BLAZE || type == EntityType.WITHER
                || type == EntityType.ENDER_DRAGON || type == EntityType.BAT;
    }

    static MotionFilter.Estimate motion(MinecraftClient mc, LivingEntity target) {
        return observe(mc, target).estimate;
    }

    static Forecast get(MinecraftClient mc, LivingEntity target) {
        TargetTrack track = observe(mc, target);
        if (track.forecast == null) {
            var estimate = track.estimate;
            Box box = target.getBoundingBox().offset(estimate.position().subtract(target.getEntityPos()));
            UnaryOperator<Vec3d> glide = target.isGliding()
                    ? ((LivingEntityAccessor) target)::oneswap$calcGlidingVelocity : null;
            Vec3d[] points = predict(estimate.position(), estimate.velocity(), track.gravity, track.filter.turn(),
                    glide, (v, offset) -> adjust(mc, target, box.offset(offset), v));
            track.forecast = new Forecast(estimate, points, box.getLengthX(), box.getLengthY(), !target.isOnGround());
        }
        return track.forecast;
    }

    private static Vec3d adjust(MinecraftClient mc, LivingEntity target, Box box, Vec3d step) {
        var moved = Entity.adjustMovementForCollisions(target, step, box, mc.world, List.of());
        double height = target.getStepHeight();
        if (height <= 0 || step.y != 0 && moved.y <= step.y || moved.horizontalLengthSquared() >= step.horizontalLengthSquared()) {
            return moved;
        }
        var up = Entity.adjustMovementForCollisions(target, new Vec3d(0, height, 0), box, mc.world, List.of());
        var across = Entity.adjustMovementForCollisions(target, step.multiply(1, 0, 1), box.offset(up), mc.world, List.of());
        if (across.horizontalLengthSquared() <= moved.horizontalLengthSquared()) return moved;
        var down = Entity.adjustMovementForCollisions(target, new Vec3d(0, step.y - up.y, 0),
                box.offset(up).offset(across), mc.world, List.of());
        return up.add(across).add(down);
    }

    interface Collision {
        Vec3d adjust(Vec3d velocity, Vec3d offset);
    }

    static Vec3d[] predict(Vec3d start, Vec3d velocity, double gravity, double turn,
                            UnaryOperator<Vec3d> glide, Collision collision) {
        Vec3d[] path = new Vec3d[ArrowBallistics.MAX_TICKS + PREVIEW_TICKS + 1];
        path[0] = start;
        for (int i = 1; i < path.length; i++) {
            if (glide != null) velocity = glide.apply(velocity);
            if (turn != 0 && i <= 20) {
                double sin = Math.sin(turn), cos = Math.cos(turn);
                velocity = new Vec3d(velocity.x * cos - velocity.z * sin, velocity.y, velocity.x * sin + velocity.z * cos);
            }
            if (gravity > 0) {
                velocity = new Vec3d(velocity.x, (velocity.y - gravity) * 0.98, velocity.z);
            }
            Vec3d moved = velocity.lengthSquared() > 1e-9
                    ? collision.adjust(velocity, path[i - 1].subtract(start)) : velocity;
            if (moved.x != velocity.x || moved.z != velocity.z) turn = 0;
            if (moved.y > velocity.y + 1e-6) {
                gravity = 0;
                glide = null;
            }
            path[i] = path[i - 1].add(moved);
            velocity = new Vec3d(moved.x == velocity.x ? velocity.x : 0,
                    moved.y == velocity.y ? velocity.y : 0, moved.z == velocity.z ? velocity.z : 0);
        }
        return path;
    }
}
