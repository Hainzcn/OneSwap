package com.oneswap.core;

import net.minecraft.util.math.Vec3d;

/** 水平两轴共享位置与速度协方差。观测间隔以逻辑刻计，跳跃和着地不参与水平滤波。 */
final class MotionFilter {
    private static final double NOISE = 0.025 * 0.025;
    private enum State { INITIAL, MOVING, RESTING }

    private final int nominalInterval;
    private Vec3d sample;
    private Vec3d position;
    private Vec3d velocity;
    private int sampleTick;
    private int received;
    private double interval;
    private State state;
    private double xx, xv, vv;
    private double maneuver;
    private boolean onGround;
    private double yawRate;
    private int turning;
    private int lastInterval;
    private double gravity;

    double turn() {
        return turning >= 2 ? yawRate : 0;
    }

    /** 盘旋须由连续两次同向角速度确认。位置校正和俯冲立即撤销转向。 */
    Estimate flight(int tick, Vec3d observed, Vec3d movement) {
        int dt = tick - sampleTick;
        if (sample == null || dt < 1 || dt > 5 || observed.squaredDistanceTo(sample) > 16 * dt * dt) {
            turning = 0;
            lastInterval = nominalInterval;
            interval = nominalInterval;
            received = tick;
            state = State.INITIAL;
            return restart(tick, observed, sample == null ? movement : Vec3d.ZERO, false, 0.6);
        }
        Vec3d measured = observed.subtract(sample).multiply(1.0 / dt);
        if (measured.lengthSquared() < 1e-10) {
            if (state != State.RESTING && dt <= Math.round(interval)) return project(tick);
            turning = 0;
            return rest(tick);
        }
        double rate = Math.atan2(velocity.x * measured.z - velocity.z * measured.x,
                velocity.x * measured.x + velocity.z * measured.z) * 2 / (dt + lastInterval);
        boolean snap = velocity.distanceTo(measured) > 0.25 || Math.abs(rate) > 0.22;
        if (snap || measured.horizontalLength() < 0.03 || velocity.horizontalLength() < 0.03
                || Math.abs(measured.y - velocity.y) > 0.1 || Math.abs(rate) < 0.004) {
            turning = 0;
        } else {
            turning = Math.abs(rate - yawRate) < 0.024 && yawRate * rate > 0 ? turning + 1 : 1;
            yawRate = Math.clamp(rate, -0.14, 0.14);
        }
        lastInterval = dt;
        interval += (dt - interval) / 4;
        received = sampleTick = tick;
        state = State.MOVING;
        sample = position = observed;
        velocity = measured;
        xx = NOISE;
        xv = 0;
        vv = snap ? 0.0036 : Math.max(0.00008, vv * 0.65);
        maneuver = snap ? 1 : Math.max(0.15, maneuver * 0.8);
        return new Estimate(position, velocity, xx, xv, vv, maneuver, snap);
    }

    MotionFilter(int trackingInterval) {
        nominalInterval = Math.clamp(trackingInterval, 1, 4);
    }

    record Estimate(Vec3d position, Vec3d velocity, double xx, double xv, double vv,
                    double maneuver, boolean snap) {
        // 往返延迟无法确定服务端快照的年龄，只扩展误差范围，不把延迟重复叠加到速度外推。
        Estimate withDelay(double ticks) {
            double extra = ticks * velocity.horizontalLength();
            return new Estimate(position, velocity, xx + extra * extra, xv, vv, maneuver, snap);
        }

        double spread(double ticks) {
            double drift = (0.003 + maneuver * 0.008) * ticks * Math.sqrt(ticks);
            return Math.sqrt(variance(ticks) + drift * drift);
        }

        double variance(double ticks) {
            return xx + ticks * (2 * xv + ticks * vv);
        }
    }

    Estimate observe(int tick, Vec3d observed, Vec3d movement, boolean grounded, double gravity) {
        this.gravity = gravity;
        boolean transition = sample != null && grounded != onGround;
        onGround = grounded;
        int gap = tick - received;
        if (sample == null || gap <= 0 || gap > 5 || sample.squaredDistanceTo(observed) > 16 * gap * gap) {
            Vec3d seed = sample == null && movement.lengthSquared() < 4 ? movement : Vec3d.ZERO;
            interval = nominalInterval;
            state = State.INITIAL;
            received = tick;
            return restart(tick, observed, seed, grounded, 0.45);
        }
        Vec3d delta = observed.subtract(sample);
        if (transition) {
            int dt = Math.max(1, tick - sampleTick);
            received = tick;
            state = State.MOVING;
            Vec3d speed = delta.multiply(1.0 / dt);
            if (!grounded && delta.y > 0) {
                double impulse = movement.y > 0 && movement.y <= 1 ? movement.y : speed.y;
                speed = new Vec3d(speed.x, dt == 1 ? delta.y : Math.max(impulse, vertical(speed.y, gravity, dt)), speed.z);
            }
            return restart(tick, observed, speed, grounded, 0.45);
        }
        if (delta.lengthSquared() < 1e-10) {
            // 插值终点在两次同步间保持不变。外推结果不能成为下一次差分的观测基准。
            if (state != State.RESTING && Math.min(gap, tick - sampleTick) <= Math.round(interval)) return project(tick);
            return rest(tick);
        }
        received = tick;
        if (state == State.RESTING) {
            state = State.MOVING;
            return restart(tick, observed, delta.multiply(1.0 / Math.round(interval)), grounded, 0.45);
        }
        // 开始跟踪时可能已处在两次同步之间。首次位置变化才能确定同步相位。
        if (state == State.MOVING) interval += (gap - interval) / 6;
        int dt = elapsed(tick, delta);
        sampleTick = state == State.INITIAL ? tick : sampleTick + dt;
        state = State.MOVING;
        Vec3d measured = delta.multiply(1.0 / dt);
        double vy = grounded ? 0 : vertical(measured.y, gravity, dt);
        Vec3d predicted = position.add(velocity.multiply(dt));
        Vec3d residual = observed.subtract(predicted).multiply(1, 0, 1);
        double p = xx + dt * (2 * xv + dt * vv);
        double innovation = residual.lengthSquared() / (p + NOISE);
        double speed = velocity.horizontalLength();
        double actual = measured.horizontalLength();
        boolean reverse = speed > 0.02 && actual > 0.02
                && measured.x * velocity.x + measured.z * velocity.z < -0.5 * speed * actual;
        boolean halted = speed > 0.04 && actual < 0.01;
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
        sample = observed;
        return project(tick);
    }

    /** 相邻同步各自可能提前或延后一刻，接收间隔与运动耗时最多相差两刻。 */
    private int elapsed(int tick, Vec3d delta) {
        int elapsed = tick - sampleTick;
        int period = (int) Math.round(interval);
        int offset = Math.abs(elapsed - period);
        if (offset > 0 && offset <= 2 && delta.horizontalLengthSquared() > 1e-6) {
            Vec3d error = delta.subtract(velocity.multiply(period));
            if (velocity.horizontalLengthSquared() < 1e-10
                    || error.horizontalLengthSquared() < 0.16 * velocity.horizontalLengthSquared()) return period;
        }
        return Math.max(1, elapsed);
    }

    private static double vertical(double average, double gravity, int ticks) {
        if (ticks <= 1 || gravity <= 0) return average;
        double factor = Math.pow(0.98, ticks);
        double terminal = -49 * gravity;
        return terminal + (average - terminal) * ticks * 0.02 / (1 - factor) * factor / 0.98;
    }

    private Estimate project(int tick) {
        int dt = tick - sampleTick;
        Vec3d speed = velocity;
        Vec3d point = position.add(velocity.multiply(dt));
        if (gravity > 0 && dt > 0) {
            double vertical = 0;
            for (int i = 0; i < dt; i++) {
                speed = new Vec3d(speed.x, (speed.y - gravity) * 0.98, speed.z);
                vertical += speed.y;
            }
            point = new Vec3d(point.x, position.y + vertical, point.z);
        }
        return new Estimate(point, speed, xx + dt * (2 * xv + dt * vv),
                xv + dt * vv, vv + Math.abs(dt) * 0.000025, maneuver, false);
    }

    private Estimate rest(int tick) {
        boolean stopped = velocity.lengthSquared() > 1e-10;
        state = State.RESTING;
        received = sampleTick = tick;
        position = sample;
        velocity = Vec3d.ZERO;
        xx = NOISE;
        xv = 0;
        vv = Math.max(0.000025, vv * 0.5);
        maneuver = stopped ? Math.min(1, maneuver + 0.65) : maneuver * 0.76;
        return new Estimate(position, velocity, xx, xv, vv, maneuver, stopped);
    }

    private Estimate restart(int tick, Vec3d point, Vec3d speed, boolean grounded, double uncertainty) {
        sampleTick = tick;
        sample = position = point;
        velocity = grounded ? speed.multiply(1, 0, 1) : speed;
        xx = NOISE;
        xv = 0;
        vv = 0.0036;
        maneuver = uncertainty;
        return new Estimate(position, velocity, xx, xv, vv, maneuver, true);
    }
}
