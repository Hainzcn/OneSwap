package com.oneswap.core;

import net.minecraft.util.math.Vec3d;

import java.util.function.BiPredicate;

/** 箭矢先移动，再应用阻力与重力。逐刻求可达球面首次经过目标的时刻，最后一段按比例截断。 */
record ArrowBallistics(Vec3d origin, Vec3d carry, double speed) {
    private static final double DRAG = 0.99F;
    private static final double GRAVITY = 0.05;
    private static final int MAX_TICKS = 80;

    record Solution(Vec3d direction, double ticks) {
    }

    Solution solve(Vec3d center, Vec3d motion) {
        if (speed <= 0 || origin.squaredDistanceTo(center) < 1e-6) {
            return null;
        }
        Vec3d relative = center.subtract(origin);
        Vec3d drift = carry;
        double radius = 0;
        double growth = speed;
        for (int tick = 0; tick < MAX_TICKS; tick++) {
            Vec3d step = tick < 4 ? motion : new Vec3d(motion.x, 0, motion.z);
            Vec3d next = relative.add(step).subtract(drift);
            if (next.length() <= radius + growth) {
                double low = 0;
                double high = 1;
                for (int i = 0; i < 20; i++) {
                    double t = (low + high) / 2;
                    if (relative.lerp(next, t).length() <= radius + growth * t) {
                        high = t;
                    } else {
                        low = t;
                    }
                }
                return new Solution(relative.lerp(next, high).normalize(), tick + high);
            }
            relative = next;
            radius += growth;
            growth *= DRAG;
            drift = nextVelocity(drift);
        }
        return null;
    }

    boolean clear(Solution solution, BiPredicate<Vec3d, Vec3d> segmentClear) {
        Vec3d velocity = solution.direction().multiply(speed).add(carry);
        Vec3d from = origin;
        for (int tick = 0; tick < solution.ticks(); tick++) {
            Vec3d to = from.add(velocity.multiply(Math.min(1, solution.ticks() - tick)));
            if (!segmentClear.test(from, to)) {
                return false;
            }
            from = to;
            velocity = nextVelocity(velocity);
        }
        return true;
    }

    private static Vec3d nextVelocity(Vec3d velocity) {
        return velocity.multiply(DRAG).add(0, -GRAVITY, 0);
    }
}
