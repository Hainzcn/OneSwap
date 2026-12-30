package com.oneswap.gui;

import com.oneswap.core.AimGuide.Area;
import com.oneswap.core.AimGuide.Kind;
import com.oneswap.core.AimGuide.Marker;
import com.oneswap.core.AimGuide.Snapshot;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** 在相机投影前完成帧间插值和限幅。计时、遮挡和出手判定始终读取最新逻辑刻。 */
final class AimMotion {
    record Frame(Snapshot current, Snapshot previous, float progress, Marker marker, Area area, Vec3d shift) {
        Vec3d direction(Vec3d from, Vec3d to) {
            return (from == null ? to : from.lerp(to, progress)).add(shift);
        }
    }

    private final OneEuroFilter direction = new OneEuroFilter();
    private final OneEuroFilter center = new OneEuroFilter();
    private Snapshot last;
    private long timestamp;

    void reset() {
        last = null;
    }

    Frame sample(Snapshot current, Snapshot previous, float progress, int strength, long now) {
        if (current == null) {
            reset();
            return null;
        }
        double dt = (now - timestamp) * 1e-9;
        if (last == null || last != current && last != previous) {
            dt = 0;
        }
        last = current;
        timestamp = now;
        float t = previous == null ? 1 : Math.clamp(progress, 0f, 1f);
        double amount = strength / 100.0;
        Marker marker = current.marker();
        Vec3d shift = Vec3d.ZERO;
        if (marker != null && previous != null) {
            Vec3d before = previous.marker().direction();
            Vec3d next = marker.direction();
            boolean urgent = marker.kind() != Kind.ARROW && marker.kind() != Kind.PEARL;
            if (urgent) {
                // 最多保留很小的出手方向误差，避免快速下落时显示上一刻的投掷角。
                t = Math.max(t, (float) (1 - 0.0015 / Math.max(1e-9, before.distanceTo(next))));
            }
            Vec3d raw = before.lerp(next, t).normalize();
            Vec3d filtered = direction.apply(raw, dt, urgent ? amount * 0.15 : amount,
                    42, urgent ? 0.0005 : 0.003).normalize();
            shift = filtered.subtract(raw);
            marker = new Marker(marker.kind(), filtered, marker.ticks());
        } else if (marker != null) {
            direction.reset(marker.direction());
        }
        Area area = current.area();
        if (area != null) {
            Area old = previous == null ? null : previous.area();
            area = interpolate(area, old, t, marker == null ? amount : 0, dt);
        }
        return new Frame(current, previous, t, marker, area, shift);
    }

    private Area interpolate(Area area, Area old, float t, double strength, double dt) {
        Box box = area.bounds();
        if (old == null) {
            center.reset(box.getCenter());
            return area;
        }
        Box before = old.bounds();
        Vec3d point = before.getCenter().lerp(box.getCenter(), t);
        Vec3d filtered = center.apply(point, dt, strength, 5, 0.025);
        Box bounds = Box.of(filtered,
                mix(before.getLengthX(), box.getLengthX(), t),
                mix(before.getLengthY(), box.getLengthY(), t),
                mix(before.getLengthZ(), box.getLengthZ(), t));
        return new Area(bounds, area.ticks(), mix(old.confidence(), area.confidence(), t));
    }

    private static double mix(double a, double b, float t) {
        return a + (b - a) * t;
    }
}
