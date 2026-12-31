package com.oneswap.gui;

import com.oneswap.core.AimGuide.Area;
import com.oneswap.core.AimGuide.Kind;
import com.oneswap.core.AimGuide.Marker;
import com.oneswap.core.AimGuide.Snapshot;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** 在相机投影前完成帧间插值和限幅。计时、遮挡和出手判定始终读取最新逻辑刻。 */
final class AimMotion {
    record Frame(Snapshot current, Snapshot previous, float progress, Marker marker, Area area, Vec3d shift,
                 float overlayOpacity) {
        int overlayTint(int color) {
            return Math.round((color >>> 24) * overlayOpacity) << 24 | color & 0xFFFFFF;
        }

        Vec3d direction(Vec3d from, Vec3d to) {
            return (from == null ? to : from.lerp(to, progress)).add(shift);
        }
    }

    private final OneEuroFilter direction = new OneEuroFilter();
    private Snapshot last;
    private long timestamp;
    private double firstCharge = -1;
    private float diameter;
    private long resized;

    void reset() {
        last = null;
        diameter = 0;
        firstCharge = -1;
    }

    float diameter(float desired, long now) {
        double dt = (now - resized) * 1e-9;
        resized = now;
        if (diameter == 0 || dt > 0.25 || dt < 0 || desired < diameter) {
            diameter = desired;
        } else {
            diameter += (desired - diameter) * (float) (1 - Math.exp(-dt / 0.065));
        }
        return diameter;
    }

    Frame sample(Snapshot current, Snapshot previous, float progress, int strength, long now) {
        if (current == null) {
            reset();
            return null;
        }
        double dt = (now - timestamp) * 1e-9;
        if (last == null || last != current && last != previous) {
            dt = 0;
            diameter = 0;
        }
        float t = previous == null ? 1 : Math.clamp(progress, 0f, 1f);
        float opacity = bowOpacity(current, previous, t);
        last = current;
        timestamp = now;
        double amount = strength / 100.0;
        Marker marker = current.marker();
        Vec3d shift = Vec3d.ZERO;
        if (previous != null) {
            Vec3d before = previous.marker().direction();
            Vec3d next = marker.direction();
            var catchPoint = marker.intercept();
            boolean rescue = catchPoint == null && marker.kind() != Kind.ARROW && marker.kind() != Kind.PEARL;
            double bound = rescue ? 0.002 : marker.kind() == Kind.CHARGE ? catchPoint.tolerance() * 0.9 : Double.POSITIVE_INFINITY;
            double gap = before.distanceTo(next);
            if (gap > bound) t = Math.max(t, (float) (1 - bound * 0.75 / gap));
            Vec3d raw = before.lerp(next, t).normalize();
            Vec3d filtered = direction.apply(raw, dt, rescue ? amount * 0.15 : amount,
                    42, Math.min(0.003, bound * 0.24)).normalize();
            shift = filtered.subtract(raw);
            marker = new Marker(marker.kind(), filtered, marker.intercept());
        } else {
            direction.reset(marker.direction());
        }
        Area area = current.area();
        if (area != null) {
            Area old = previous == null ? null : previous.area();
            area = interpolate(area, old, t);
        }
        return new Frame(current, previous, t, marker, area, shift, opacity);
    }

    private float bowOpacity(Snapshot current, Snapshot previous, float progress) {
        var shot = current.shot();
        if (shot == null || !shot.bow()) {
            firstCharge = -1;
            return 1;
        }
        if (last == null || last.shot() == null || shot.charge() < last.shot().charge()) {
            firstCharge = -1;
        }
        // 远处目标在低蓄力时可能无解，首次可见的瞄点才是淡入起点。
        if (firstCharge < 0) {
            firstCharge = shot.charge();
        }
        double charge = previous == null ? shot.charge()
                : mix(previous.shot().charge(), shot.charge(), progress);
        return drawOpacity(firstCharge, charge);
    }

    static float drawOpacity(double first, double charge) {
        if (charge >= 1 || first >= 1) {
            return 1;
        }
        double u = Math.clamp((charge - first) / (1 - first), 0, 1);
        return (float) (0.2 + 0.8 * u * u * (3 - 2 * u));
    }

    private Area interpolate(Area area, Area old, float t) {
        Box box = area.bounds();
        if (old == null) {
            return area;
        }
        Box before = old.bounds();
        Vec3d point = before.getCenter().lerp(box.getCenter(), t);
        Box bounds = Box.of(point,
                mix(before.getLengthX(), box.getLengthX(), t),
                mix(before.getLengthY(), box.getLengthY(), t),
                mix(before.getLengthZ(), box.getLengthZ(), t));
        return new Area(bounds, area.ticks(), mix(old.confidence(), area.confidence(), t));
    }

    private static double mix(double a, double b, float t) {
        return a + (b - a) * t;
    }
}
