package com.oneswap.core;

import com.oneswap.mixin.FireworkRocketAccessor;
import com.oneswap.mixin.LivingEntityAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.projectile.FireworkRocketEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.UnaryOperator;

/** 同一刻的候选共用下落轨迹。时间以当前刻为零，碰撞落地的那一刻不再允许砸击。 */
final class MaceReach {
    record Window(double enter, double exit) {}

    private final List<Vec3d> eyes;
    private final double radiusSquared;
    private final double minX, minZ, maxX, maxZ;
    private final double thresholdY;

    MaceReach(List<Vec3d> eyes, double radius, double remainingDrop) {
        this.eyes = eyes;
        radiusSquared = radius * radius;
        thresholdY = eyes.getFirst().y - remainingDrop;
        double left = eyes.getFirst().x, right = left, back = eyes.getFirst().z, front = back;
        for (var eye : eyes) {
            left = Math.min(left, eye.x);
            right = Math.max(right, eye.x);
            back = Math.min(back, eye.z);
            front = Math.max(front, eye.z);
        }
        minX = left - radius;
        maxX = right + radius;
        minZ = back - radius;
        maxZ = front + radius;
    }

    @FunctionalInterface
    interface Motion {
        Vec3d step(Vec3d velocity, int tick);
    }

    static MaceReach predict(MinecraftClient mc, double threshold) {
        var player = mc.player;
        var body = player.getBoundingBox();
        Vec3d eye = player.getEyePos();
        Motion motion;
        if (player.isGliding()) {
            // 俯冲按滑翔姿态移动，攻击距离按收翼后恢复的眼高估计。
            eye = player.getEntityPos().add(0, player.getEyeHeight(EntityPose.STANDING), 0);
            int boost = 0;
            for (var rocket : mc.world.getEntitiesByClass(FireworkRocketEntity.class, body.expand(4),
                    r -> ((FireworkRocketAccessor) r).oneswap$getShooter() == player)) {
                var fireworks = rocket.getStack().get(DataComponentTypes.FIREWORKS);
                int flight = fireworks == null ? 0 : fireworks.flightDuration();
                // 服务端随机寿命不随实体同步。按 0–5 与 0–6 两次随机数的均值估计，逐刻复查。
                boost = Math.max(boost, Math.max(1, 10 * (1 + flight) + 6 - rocket.age));
            }
            motion = glide(((LivingEntityAccessor) player)::oneswap$calcGlidingVelocity,
                    player.getRotationVector(), boost);
        } else {
            motion = falling(player.getFinalGravity());
        }
        var eyes = fall(eye, player.getVelocity(), motion, 80,
                (v, offset) -> Entity.adjustMovementForCollisions(player, v, body.offset(offset), mc.world, List.of()));
        return new MaceReach(eyes, player.getEntityInteractionRange(), Math.max(1.5, threshold) - player.fallDistance);
    }

    static Motion falling(double gravity) {
        return (velocity, tick) -> tick == 1 ? velocity : LandingPhysics.nextVelocity(velocity, gravity);
    }

    static Motion glide(UnaryOperator<Vec3d> physics, Vec3d look, int boostTicks) {
        // 逻辑刻末的玩家速度已包含本刻烟花推力；滑翔速度在下一次位移前结算。
        Vec3d thrust = look.multiply(0.85);
        return (velocity, tick) -> physics.apply(tick > 1 && tick <= boostTicks + 1
                ? velocity.multiply(0.5).add(thrust) : velocity);
    }

    static List<Vec3d> fall(Vec3d eye, Vec3d velocity, Motion motion, int ticks, TargetTrack.Collision collision) {
        var eyes = new ArrayList<Vec3d>(ticks + 1);
        eyes.add(eye);
        Vec3d offset = Vec3d.ZERO;
        for (int t = 1; t <= ticks; t++) {
            Vec3d step = motion.step(velocity, t);
            if (step.y >= 0) break;
            Vec3d moved = collision.adjust(step, offset);
            if (moved.y > step.y + 1e-6) break;
            offset = offset.add(moved);
            eyes.add(eye.add(offset));
            if (offset.y < -TargetScan.RANGE) break;
            velocity = moved == step ? moved : new Vec3d(moved.x == step.x ? moved.x : 0,
                    moved.y, moved.z == step.z ? moved.z : 0);
        }
        return eyes;
    }

    boolean inCylinder(Box box, Vec3d motion) {
        int ticks = eyes.size() - 1;
        if (box.maxX + Math.max(0, motion.x * ticks) < minX || box.minX + Math.min(0, motion.x * ticks) > maxX
                || box.maxZ + Math.max(0, motion.z * ticks) < minZ || box.minZ + Math.min(0, motion.z * ticks) > maxZ) {
            return false;
        }
        for (int i = 0; i < eyes.size(); i++) {
            Vec3d eye = eyes.get(i);
            double x = eye.x - motion.x * i, z = eye.z - motion.z * i;
            double dx = x - Math.clamp(x, box.minX, box.maxX);
            double dz = z - Math.clamp(z, box.minZ, box.maxZ);
            if (dx * dx + dz * dz <= radiusSquared) return true;
        }
        return false;
    }

    /** 至少有一个可出手的逻辑刻才发布窗口。只在几何边界细分，避免逐帧重做碰撞和遮挡查询。 */
    Window window(Box box, Vec3d motion, BiPredicate<Vec3d, Vec3d> clear) {
        int first = -1;
        for (int i = 0; i < eyes.size(); i++) {
            Vec3d eye = eyes.get(i);
            boolean inside = reachable(eye, i, box, motion);
            if (inside && clear.test(eye, box.getCenter().add(motion.multiply(i)))) {
                if (first < 0) first = i;
            } else if (first >= 0) {
                double exit = inside ? i - 1 : boundary(i - 1, i, box, motion);
                return new Window(entry(first, box, motion), exit);
            }
        }
        return first < 0 ? null : new Window(entry(first, box, motion), eyes.size() - 1);
    }

    private double entry(int first, Box box, Vec3d motion) {
        if (first == 0 || reachable(eyes.get(first - 1), first - 1, box, motion)) return first;
        return boundary(first, first - 1, box, motion);
    }

    private double boundary(int inside, int outside, Box box, Vec3d motion) {
        double a = inside, b = outside;
        int start = Math.min(inside, outside);
        for (int i = 0; i < 10; i++) {
            double t = (a + b) * 0.5;
            Vec3d eye = eyes.get(start).lerp(eyes.get(start + 1), t - start);
            if (reachable(eye, t, box, motion)) a = t;
            else b = t;
        }
        return a;
    }

    private boolean reachable(Vec3d eye, double t, Box box, Vec3d motion) {
        return eye.y < thresholdY && box.squaredMagnitude(eye.subtract(motion.multiply(t))) <= radiusSquared;
    }
}
