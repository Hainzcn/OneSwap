package com.oneswap.gui;

import net.minecraft.util.math.Vec3d;

/** 三个分量共用由速度模长决定的截止频率，避免斜向运动时各轴产生不同延迟。 */
final class OneEuroFilter {
    private Vec3d input;
    private Vec3d output;
    private Vec3d velocity;

    void reset(Vec3d value) {
        input = output = value;
        velocity = Vec3d.ZERO;
    }

    Vec3d apply(Vec3d value, double seconds, double strength, double beta, double maxError) {
        if (input == null || strength <= 0 || !(seconds > 0 && seconds <= 0.12)) {
            reset(value);
            return value;
        }
        Vec3d measured = value.subtract(input).multiply(1 / seconds);
        input = value;
        velocity = velocity.lerp(measured, alpha(seconds, 6));
        double cutoff = 3.0 / strength + beta * velocity.length();
        Vec3d smoothed = output.lerp(value, alpha(seconds, cutoff));
        double error = smoothed.distanceTo(value);
        output = error > maxError ? value.lerp(smoothed, maxError / error) : smoothed;
        return output;
    }

    private static double alpha(double seconds, double frequency) {
        double ratio = 2 * Math.PI * frequency * seconds;
        return ratio / (1 + ratio);
    }
}
