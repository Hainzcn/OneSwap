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
import java.util.function.IntFunction;
import java.util.function.UnaryOperator;

/** 同一实体每逻辑刻只有一份预测，渲染帧不参与观测。失去目标后不在后台继续跟踪。 */
final class TargetTrack {
    static final int PREVIEW_TICKS = 10;
    private static final Map<LivingEntity, TargetTrack> ACTIVE = new IdentityHashMap<>();
    private MotionFilter filter;
    private boolean flying;
    private boolean gliding;
    private int tick = Integer.MIN_VALUE;
    private MotionFilter.Estimate estimate;
    private double gravity;
    private Forecast forecast;

    private TargetTrack(LivingEntity target) {
        filter = new MotionFilter(target.getType().getTrackTickInterval());
    }

    record Forecast(MotionFilter.Estimate estimate, IntFunction<Vec3d> feet, double width, double height, boolean airborne) {
        Vec3d center(int time) {
            return feet.apply(time).add(0, height / 2, 0);
        }

        Box swept(Box body, int horizon) {
            var aligned = body.offset(center(0).subtract(body.getCenter()));
            if (!airborne && estimate != null && estimate.velocity().lengthSquared() == 0) return aligned;
            var start = feet.apply(0);
            double x0 = start.x, y0 = start.y, z0 = start.z, x1 = x0, y1 = y0, z1 = z0;
            for (int i = 1; i <= horizon; i++) {
                var p = feet.apply(i);
                x0 = Math.min(x0, p.x);
                y0 = Math.min(y0, p.y);
                z0 = Math.min(z0, p.z);
                x1 = Math.max(x1, p.x);
                y1 = Math.max(y1, p.y);
                z1 = Math.max(z1, p.z);
            }
            return new Box(aligned.minX + x0 - start.x, aligned.minY + y0 - start.y, aligned.minZ + z0 - start.z,
                    aligned.maxX + x1 - start.x, aligned.maxY + y1 - start.y, aligned.maxZ + z1 - start.z);
        }

        Vec3d centerAt(double time) {
            int t = (int) time;
            return t == time ? center(t) : center(t).lerp(center(t + 1), time - t);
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
            boolean flying = !grounded && !target.isGliding() && autonomous(target);
            if (track.flying != flying || track.gliding != target.isGliding()) {
                track.filter = new MotionFilter(target.getType().getTrackTickInterval());
                track.flying = flying;
                track.gliding = target.isGliding();
            }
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
            var points = predict(estimate.position(), estimate.velocity(), track.gravity, track.filter.turn(),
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

    /** 同一条轨迹仅推进到消费者要求的最远刻，重复查询不重复访问世界。 */
    static IntFunction<Vec3d> predict(Vec3d start, Vec3d velocity, double gravity, double turn,
                                      UnaryOperator<Vec3d> glide, Collision collision) {
        return new IntFunction<>() {
            private final Vec3d[] points = new Vec3d[ArrowBallistics.MAX_TICKS + PREVIEW_TICKS + 1];
            private final double sin = Math.sin(turn), cos = Math.cos(turn);
            private Vec3d speed = velocity;
            private boolean turning = turn != 0;
            private boolean landed;
            private int computed;

            @Override
            public Vec3d apply(int tick) {
                if (computed == 0) points[0] = start;
                while (computed < tick) {
                    var previous = points[computed];
                    if (!landed && glide != null) speed = glide.apply(speed);
                    if (turning && computed < 20) {
                        speed = new Vec3d(speed.x * cos - speed.z * sin, speed.y, speed.x * sin + speed.z * cos);
                    }
                    if (!landed && gravity > 0) {
                        speed = new Vec3d(speed.x, (speed.y - gravity) * 0.98, speed.z);
                    }
                    Vec3d moved = speed.lengthSquared() > 1e-9
                            ? collision.adjust(speed, previous.subtract(start)) : speed;
                    if (moved.x != speed.x || moved.z != speed.z) turning = false;
                    if (moved.y > speed.y + 1e-6) landed = true;
                    points[++computed] = previous.add(moved);
                    if (!moved.equals(speed)) {
                        speed = new Vec3d(moved.x == speed.x ? speed.x : 0,
                                moved.y == speed.y ? speed.y : 0, moved.z == speed.z ? speed.z : 0);
                    }
                }
                return points[tick];
            }
        };
    }
}
