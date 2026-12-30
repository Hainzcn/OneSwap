package com.oneswap.core;

import net.minecraft.util.math.Vec3d;

import java.util.List;

/** 在垂直于发射方向的平面上以格为单位描述目标截面、弹道散度与走位分布。 */
record AimModel(Vec3d axis, Vec3d right, Vec3d up, double reach, double width, double height,
                double sx, double sy, List<Mode> modes) {
    record Mode(double x, double y, double weight) {}

    static AimModel of(ArrowBallistics arrow, ArrowBallistics.Solution hit, TargetTrack.Forecast target) {
        return of(arrow, hit, target.width(), target.height(), target.airborne(), target.estimate(),
                target.centerAt(hit.ticks()).subtract(target.center(0)));
    }

    static AimModel of(ArrowBallistics arrow, ArrowBallistics.Solution hit, double boxWidth, double boxHeight,
                       boolean airborne, MotionFilter.Estimate estimate, Vec3d displacement) {
        double t = hit.ticks();
        Vec3d axis = hit.direction();
        Vec3d right = rightOf(axis);
        Vec3d up = right.crossProduct(axis).normalize();
        double reach = ArrowBallistics.reach(t, arrow.speed());
        double margin = ArrowBallistics.margin(t);
        double width = boxWidth * 0.5 + margin;
        double height = (boxHeight * 0.5 + margin) * Math.abs(up.y) + Math.abs(axis.y) * width;
        double scatter = reach * 0.0172275 / Math.sqrt(6);
        double spread = estimate.spread(t);
        double sx = Math.hypot(scatter, spread);
        double sy = Math.hypot(scatter, Math.hypot(spread * axis.y, (airborne ? 0.065 : 0.007) * t * up.y));
        Vec3d travel = displacement.multiply(1, 0, 1);
        double change = Math.min(0.62, (estimate.maneuver() * 0.65 + 0.004 * t) * Math.min(1, travel.length()));
        Mode forward = new Mode(0, 0, 1 - change);
        double x = -travel.dotProduct(right), y = -travel.dotProduct(up);
        List<Mode> modes = change == 0 ? List.of(forward) : List.of(forward,
                new Mode(x, y, change * 0.65), new Mode(2 * x, 2 * y, change * 0.35));
        return new AimModel(axis, right, up, reach, width, height, sx, sy, modes);
    }

    double chance(double x, double y) {
        double sum = 0;
        for (var mode : modes) {
            sum += mode.weight * mass(x - mode.x, width, sx) * mass(y - mode.y, height, sy);
        }
        return Math.clamp(sum, 0, 1);
    }

    static Vec3d rightOf(Vec3d axis) {
        return axis.horizontalLength() > 1e-6 ? new Vec3d(-axis.z, 0, axis.x).normalize() : new Vec3d(1, 0, 0);
    }

    static double mass(double offset, double radius, double sigma) {
        return cdf((radius - offset) / sigma) - cdf((-radius - offset) / sigma);
    }

    private static double cdf(double z) {
        return 0.5 + 0.5 * Math.tanh(0.79788456 * (z + 0.044715 * z * z * z));
    }
}
