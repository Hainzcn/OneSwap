package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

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

        double spread(double ticks) {
            double turn = estimate.maneuver();
            double drift = (0.003 + turn * 0.008) * ticks * Math.sqrt(ticks);
            return Math.sqrt(estimate.variance(ticks) + drift * drift);
        }
    }

    static void begin(int tick) {
        ACTIVE.values().removeIf(track -> tick - track.tick > 1 || tick < track.tick);
    }

    static void clear() {
        ACTIVE.clear();
    }

    static Forecast previous(Entity entity, int tick) {
        var track = ACTIVE.get(entity);
        if (track == null || track.tick != tick - 1 || track.forecast == null) return null;
        var forecast = track.forecast;
        return forecast.center(1).squaredDistanceTo(entity.getBoundingBox().getCenter()) < 1
                && forecast.estimate().velocity().squaredDistanceTo(Targeting.movement(entity)) < 0.16 ? forecast : null;
    }

    private static TargetTrack observe(MinecraftClient mc, LivingEntity target) {
        TargetTrack track = ACTIVE.computeIfAbsent(target, TargetTrack::new);
        int now = mc.player.age;
        if (now != track.tick) {
            track.tick = now;
            var interpolation = target.getInterpolator();
            Vec3d sample = interpolation == null ? target.getEntityPos() : interpolation.getLerpedPos();
            boolean grounded = target.isOnGround();
            boolean freeFall = !grounded && !target.isGliding() && !target.isTouchingWater()
                    && !target.hasVehicle() && !target.isClimbing() && !target.isInLava()
                    && !target.hasStatusEffect(StatusEffects.LEVITATION);
            track.gravity = freeFall ? target.getFinalGravity() : 0;
            track.estimate = track.filter.observe(now, sample, Targeting.movement(target), grounded, track.gravity);
            track.forecast = null;
        }
        return track;
    }

    static MotionFilter.Estimate motion(MinecraftClient mc, LivingEntity target) {
        return observe(mc, target).estimate;
    }

    static Forecast get(MinecraftClient mc, LivingEntity target) {
        TargetTrack track = observe(mc, target);
        if (track.forecast == null) {
            var entry = mc.player.networkHandler.getPlayerListEntry(mc.player.getUuid());
            double delay = entry == null ? 0 : Math.clamp(entry.getLatency() / 100.0, 0, 4);
            var estimate = track.estimate.withDelay(delay);
            Box box = target.getBoundingBox().offset(estimate.position().subtract(target.getEntityPos()));
            Vec3d[] points = predict(estimate.position(), estimate.velocity(), track.gravity,
                    (velocity, offset) -> Entity.adjustMovementForCollisions(target, velocity, box.offset(offset), mc.world, List.of()));
            track.forecast = new Forecast(estimate, points, box.getLengthX(), box.getLengthY(), !target.isOnGround());
        }
        return track.forecast;
    }

    interface Collision {
        Vec3d adjust(Vec3d velocity, Vec3d offset);
    }

    static Vec3d[] predict(Vec3d start, Vec3d velocity, double gravity, Collision collision) {
        Vec3d[] path = new Vec3d[ArrowBallistics.MAX_TICKS + PREVIEW_TICKS + 1];
        path[0] = start;
        for (int i = 1; i < path.length; i++) {
            if (gravity > 0) {
                velocity = new Vec3d(velocity.x, (velocity.y - gravity) * 0.98, velocity.z);
            }
            Vec3d moved = i <= 40 && velocity.lengthSquared() > 1e-9
                    ? collision.adjust(velocity, path[i - 1].subtract(start)) : velocity;
            if (moved.y > velocity.y + 1e-6) {
                gravity = 0;
            }
            path[i] = path[i - 1].add(moved);
            velocity = new Vec3d(moved.x == velocity.x ? velocity.x : 0,
                    moved.y == velocity.y ? velocity.y : 0, moved.z == velocity.z ? velocity.z : 0);
        }
        return path;
    }
}
