package com.oneswap.core;

import net.minecraft.util.math.Vec3d;

/** 预测窗口以原版移动结算为单位，风弹从眼睛出发并继承上一刻的位移。 */
final class LandingPhysics {
    static final double AIR_DRAG = 0.91;

    record Wind(Vec3d direction, double time) {
    }

    private LandingPhysics() {
    }

    // 1.21.11 LivingEntity.computeFallDamage 先乘方块和属性倍率，最后向下取整。
    static int damage(double distance, double safe, double multiplier) {
        return Math.max(0, (int) Math.floor((distance + 1e-6 - safe) * multiplier));
    }

    static Vec3d nextVelocity(Vec3d velocity, double gravity) {
        return new Vec3d(velocity.x * AIR_DRAG, (velocity.y - gravity) * 0.98, velocity.z * AIR_DRAG);
    }

    static Wind wind(Vec3d delta, Vec3d carry) {
        if (delta.y >= 0) {
            return null;
        }
        Vec3d unit = delta.normalize();
        double along = carry.dotProduct(unit);
        double perpendicularSq = carry.lengthSquared() - along * along;
        double remaining = PearlBallistics.SPEED * PearlBallistics.SPEED - perpendicularSq;
        if (remaining <= 0) {
            return null;
        }
        double speed = along + Math.sqrt(remaining);
        if (speed <= 1e-6) {
            return null;
        }
        double time = delta.length() / speed;
        Vec3d direction = delta.multiply(1 / time).subtract(carry).normalize();
        return new Wind(direction, time);
    }

    static boolean inWindow(double drop, Vec3d velocity, double gravity, int landingTick, double arrival) {
        if (arrival <= 0 || arrival > landingTick || !Double.isFinite(arrival)) {
            return false;
        }
        for (double left = arrival; left > 0; left--) {
            drop += velocity.y * Math.min(1, left);
            velocity = nextVelocity(velocity, gravity);
        }
        return drop <= 1.45;
    }
}
