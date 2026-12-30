package com.oneswap.core;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.function.BiPredicate;

/** 方向、切平面角半径与命中把握只依赖弹道和运动模型。遮挡采样位置改变时禁止跨掩体插值。 */
public record AimSolution(Vec3d direction, double radius, double confidence, int sample) {
    private static final double[] RINGS = {0.45, 0.85};
    private static final int[][] OFFSETS = {
            {0, 1}, {-1, 0}, {1, 0}, {0, -1}, {-1, 1}, {1, 1}, {-1, -1}, {1, -1}
    };

    static AimSolution center(AimModel model) {
        return new AimSolution(model.axis(), radius(model), model.chance(0, 0), 0);
    }

    private static double radius(AimModel model) {
        return Math.min(extent(model.width(), model.sx()), extent(model.height(), model.sy())) / model.reach();
    }

    /** 取单轴命中概率达到中心值 85% 的最大偏移，限制在有效碰撞截面内。 */
    static double extent(double halfSize, double sigma) {
        double threshold = AimModel.mass(0, halfSize, sigma) * 0.85;
        double lo = 0, hi = halfSize;
        for (int i = 0; i < 9; i++) {
            double mid = (lo + hi) * 0.5;
            if (AimModel.mass(mid, halfSize, sigma) >= threshold) lo = mid;
            else hi = mid;
        }
        return lo;
    }

    static AimSolution solve(AimModel model, ArrowBallistics arrow, ArrowBallistics.Solution hit,
                             TargetTrack.Forecast target, BiPredicate<Vec3d, Vec3d> clear) {
        if (arrow.clear(hit, clear)) return center(model);

        double t = hit.ticks();
        Box bounds = Box.of(Vec3d.ZERO, target.width(), target.height(), target.width())
                .expand(ArrowBallistics.margin(t));
        double radius = radius(model);
        int index = 0;
        for (double fraction : RINGS) {
            for (int[] offset : OFFSETS) {
                index++;
                double x = offset[0] * fraction * model.width();
                double y = offset[1] * fraction * model.height();
                Vec3d direction = model.axis().multiply(model.reach())
                        .add(model.right().multiply(x)).add(model.up().multiply(y)).normalize();
                // 固定相遇时刻时，继承速度和重力项相消，方向差决定实际落点偏移。
                Vec3d delta = direction.subtract(model.axis()).multiply(model.reach());
                if (!bounds.contains(delta) || !arrow.clear(new ArrowBallistics.Solution(direction, t), clear)) continue;
                double limit = Math.min(model.width() - Math.abs(x), model.height() - Math.abs(y));
                double r = Math.min(radius, Math.min(limit, Math.hypot(x, y) * 0.5) / model.reach());
                if (!tipsClear(direction, r, model, bounds, arrow, t, clear)) r = 0;
                return new AimSolution(direction, r, model.chance(x, y), index);
            }
        }
        return null;
    }

    private static boolean tipsClear(Vec3d direction, double radius, AimModel model, Box bounds,
                                     ArrowBallistics arrow, double ticks, BiPredicate<Vec3d, Vec3d> clear) {
        for (int i = 0; i < 4; i++) {
            var side = direction.add(model.right().multiply(OFFSETS[i][0] * radius))
                    .add(model.up().multiply(OFFSETS[i][1] * radius)).normalize();
            if (!bounds.contains(side.subtract(model.axis()).multiply(model.reach()))
                    || !arrow.clear(new ArrowBallistics.Solution(side, ticks), clear)) return false;
        }
        return true;
    }
}
