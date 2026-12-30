package com.oneswap.core;

import net.minecraft.util.math.Vec3d;

/** 水平两轴共享位置与速度协方差。观测间隔以逻辑刻计，跳跃和着地不参与水平滤波。 */
final class MotionFilter {
    private static final double NOISE = 0.025 * 0.025;
    private Vec3d sample;
    private Vec3d position;
    private Vec3d velocity;
    private int time;
    private int lastChange;
    private int coast;
    private double xx, xv, vv;
    private double maneuver;

    record Estimate(Vec3d position, Vec3d velocity, double xx, double xv, double vv,
                    double maneuver, boolean snap) {
        // 往返延迟无法确定服务端快照的年龄，只扩展误差范围，不把延迟重复叠加到速度外推。
        Estimate withDelay(double ticks) {
            double extra = ticks * velocity.horizontalLength();
            return new Estimate(position, velocity, xx + extra * extra, xv, vv, maneuver, snap);
        }

        double variance(double ticks) {
            return xx + ticks * (2 * xv + ticks * vv);
        }
    }

    Estimate observe(int tick, Vec3d observed, Vec3d initial, boolean grounded, double gravity) {
        int dt = tick - time;
        if (sample == null || dt <= 0 || dt > 5 || sample.squaredDistanceTo(observed) > 16 * dt * dt) {
            Vec3d seed = sample == null && initial.lengthSquared() < 4 ? initial : Vec3d.ZERO;
            lastChange = tick;
            coast = 1;
            return restart(tick, observed, seed, grounded, 0.45);
        }
        Vec3d delta = observed.subtract(sample);
        boolean repeated = delta.lengthSquared() < 1e-10;
        if (repeated && dt <= coast && velocity.horizontalLength() > 0.04) {
            // 插值终点未变时只外推，避免把同一份同步数据重复当作新观测。
            return new Estimate(position.add(velocity.multiply(dt)), velocity, xx + dt * (2 * xv + dt * vv),
                    xv + dt * vv, vv + dt * 0.000025, maneuver, false);
        }
        Vec3d measured = delta.multiply(1.0 / dt);
        double vy = grounded ? 0 : measured.y - gravity * (dt - 1) * 0.5;
        Vec3d predicted = position.add(velocity.multiply(dt));
        Vec3d residual = observed.subtract(predicted).multiply(1, 0, 1);
        double p = xx + dt * (2 * xv + dt * vv);
        double innovation = residual.lengthSquared() / (p + NOISE);
        boolean reverse = measured.x * velocity.x + measured.z * velocity.z < -0.003;
        boolean halted = velocity.horizontalLength() > 0.09 && measured.horizontalLength() < 0.025;
        if (!repeated) {
            coast = tick - lastChange == 3 ? 2 : 1;
            lastChange = tick;
        }
        if (reverse || halted || residual.length() > 0.14 * dt && innovation > 6) {
            return restart(tick, observed, new Vec3d(measured.x, vy, measured.z),
                    grounded, Math.min(1, maneuver + 0.65));
        }
        maneuver = Math.min(1, maneuver * 0.76 + 0.025 * Math.max(0, innovation - 3));
        double accel = 0.003 + 0.035 * maneuver;
        double q = accel * accel * dt * dt;
        p += q * dt * dt * 0.25;
        double covariance = xv + dt * (vv + q / 2);
        double kx = p / (p + NOISE);
        double kv = covariance / (p + NOISE);
        xx = (1 - kx) * p;
        xv = (1 - kx) * covariance;
        vv = Math.max(0, vv + q - kv * covariance);
        position = new Vec3d(predicted.x + kx * residual.x, observed.y, predicted.z + kx * residual.z);
        velocity = new Vec3d(velocity.x + kv * residual.x, vy, velocity.z + kv * residual.z);
        time = tick;
        sample = observed;
        return estimate(false);
    }

    private Estimate restart(int tick, Vec3d point, Vec3d speed, boolean grounded, double uncertainty) {
        time = tick;
        sample = position = point;
        velocity = grounded ? speed.multiply(1, 0, 1) : speed;
        xx = NOISE;
        xv = 0;
        vv = 0.0036;
        maneuver = uncertainty;
        return estimate(true);
    }

    private Estimate estimate(boolean snap) {
        return new Estimate(position, velocity, xx, xv, vv, maneuver, snap);
    }
}
