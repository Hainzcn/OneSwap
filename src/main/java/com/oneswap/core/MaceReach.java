package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.DoubleFunction;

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

    static MaceReach predict(MinecraftClient mc, double threshold) {
        var player = mc.player;
        double height = player.getEyeY() - player.getY();
        return new MaceReach(PlayerPath.of(mc).descent(height, PlayerPath.HORIZON), player.getEntityInteractionRange(),
                Math.max(1.5, threshold) - player.fallDistance);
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
    Window window(Box box, DoubleFunction<Vec3d> motion, BiPredicate<Vec3d, Vec3d> clear) {
        int first = -1;
        for (int i = 0; i < eyes.size(); i++) {
            Vec3d eye = eyes.get(i);
            boolean inside = reachable(eye, i, box, motion);
            if (inside && clear.test(eye, box.getCenter().add(motion.apply(i)))) {
                if (first < 0) first = i;
            } else if (first >= 0) {
                double exit = inside ? i - 1 : boundary(i - 1, i, box, motion, clear);
                return new Window(entry(first, box, motion, clear), exit);
            }
        }
        return first < 0 ? null : new Window(entry(first, box, motion, clear), eyes.size() - 1);
    }

    private double entry(int first, Box box, DoubleFunction<Vec3d> motion, BiPredicate<Vec3d, Vec3d> clear) {
        if (first == 0 || reachable(eyes.get(first - 1), first - 1, box, motion)) return first;
        return boundary(first, first - 1, box, motion, clear);
    }

    private double boundary(int inside, int outside, Box box, DoubleFunction<Vec3d> motion,
                            BiPredicate<Vec3d, Vec3d> clear) {
        double a = inside, b = outside;
        int start = Math.min(inside, outside);
        for (int i = 0; i < 10; i++) {
            double t = (a + b) * 0.5;
            Vec3d eye = eyes.get(start).lerp(eyes.get(start + 1), t - start);
            if (reachable(eye, t, box, motion)) a = t;
            else b = t;
        }
        var eye = eyes.get(start).lerp(eyes.get(start + 1), a - start);
        return clear.test(eye, box.getCenter().add(motion.apply(a))) ? a : inside;
    }

    private boolean reachable(Vec3d eye, double t, Box box, DoubleFunction<Vec3d> motion) {
        return eye.y < thresholdY && box.squaredMagnitude(eye.subtract(motion.apply(t))) < radiusSquared;
    }
}
