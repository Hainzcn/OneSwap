package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimGuide;
import com.oneswap.core.AirLanding;
import com.oneswap.core.ProjectileForecast;
import com.oneswap.core.ProjectileForecast.Prediction;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 每帧在世界坐标中采样一次，绘制阶段不保留实体引用，也不重新求解碰撞。 */
final class WorldMarkers {
    record Face(Vec3d a, Vec3d b, Vec3d c, Vec3d d, int color) {}
    record Stroke(List<Vec3d> points, boolean dashed, int color) {}

    private static final int COURSE = 0x8051E5D6;
    private static final int ACTION = 0x80FFA24C;
    private static final int SHOT = 0xDCFFE9B4;
    private static final int SELF_PEARL = 0xDCCF94FF;
    private static final int OTHER_PEARL = 0xDCFF86BD;
    final List<Face> faces = new ArrayList<>();
    final List<Stroke> strokes = new ArrayList<>();

    void collect(MinecraftClient mc, CombatFrame sample) {
        var cfg = OneSwapConfig.get();
        var scene = sample.scene();
        var old = sample.old();
        float progress = sample.progress();
        if (scene.landing() != null) landing(scene.landing(), progress);
        var main = sample.aim();
        if (main != null && main.area() != null) area(main.area(), main.marker().kind(), sample.color());
        if (cfg.arrowGuide && !scene.path().isEmpty()) {
            boolean continuous = old != null && Objects.equals(scene.assist(), old.assist());
            preview(scene.path(), continuous ? old.path() : List.of(), progress, SHOT);
        }
        if (cfg.arrowGuide && cfg.targetTrail) {
            if (main != null && main.current().shot() != null) {
                var prior = sample.priorTarget();
                preview(main.current().shot().targetPath(), prior == null ? List.of() : prior.targetPath(), progress, 0xB072DDFF);
            }
            if (scene.lines()) {
                for (var target : sample.targets()) {
                    if (target.mark().primary() || target.predicted() == null) continue;
                    strokes.add(new Stroke(List.of(target.center(), target.predicted()), true, 0x9972DDFF));
                }
            }
        }
        if (cfg.incomingAim) {
            for (var aim : scene.aims().values()) {
                if (!aim.matches(mc)) continue;
                var prior = old == null ? null : old.aims().get(aim.uuid());
                preview(aim.path(), aim.continues(prior) ? prior.path() : List.of(), progress,
                        aim.intersects() ? 0xC3FFB766 : 0x69FFB766);
            }
        }
        for (var p : sample.projectiles()) {
            projectile(p, progress);
        }
    }

    private void preview(List<Vec3d> path, List<Vec3d> old, float progress, int color) {
        if (path.size() < 2) return;
        boolean blend = old.size() >= 2 && old.getFirst().squaredDistanceTo(path.getFirst()) < 4
                && old.getLast().squaredDistanceTo(path.getLast()) < 4;
        strokes.add(new Stroke(blend ? interpolate(path, old, progress) : path, true, color));
    }

    private static List<Vec3d> interpolate(List<Vec3d> path, List<Vec3d> old, float progress) {
        var points = new ArrayList<Vec3d>(path.size());
        for (int i = 0; i < path.size(); i++) {
            var before = i == path.size() - 1 ? old.getLast() : old.get(Math.min(i, old.size() - 1));
            points.add(before.lerp(path.get(i), progress));
        }
        return points;
    }

    private static int color(Prediction p) {
        boolean own = p.source() == ProjectileForecast.Source.SELF;
        if (p.kind() == ProjectileForecast.Kind.PEARL) return own ? SELF_PEARL : OTHER_PEARL;
        if (own) return SHOT;
        return p.source() == ProjectileForecast.Source.HOSTILE ? 0xDCFFA568 : 0xDCB6B9C2;
    }

    void projectile(CombatFrame.Projectile sample, float progress) {
        var p = sample.shot();
        if (p.path().isEmpty()) return;
        var prior = connects(sample.prior(), p) ? sample.prior() : null;
        var points = flight(p, prior, sample.position(), progress);
        int color = color(p);
        int split = sample.warn() ? Math.max(0, points.size() - 4) : points.size() - 1;
        if (sample.whole() && split > 0) strokes.add(new Stroke(points.subList(0, split + 1), !p.launched(), color));
        if (sample.warn() && points.size() > 1) {
            strokes.add(new Stroke(points.subList(split, points.size()), false, AimStyle.danger(p.risk())));
        }
        if (!sample.whole() || !p.showsImpact()) return;
        double radius = p.kind() == ProjectileForecast.Kind.PEARL ? 0.12 : 0.075;
        impact(points.getLast(), p.side(), p.direction(), radius, color);
        if (p.arrival() != null) {
            var body = p.arrival();
            if (prior != null) body = body.offset(prior.arrival().getCenter().subtract(body.getCenter()).multiply(1 - progress));
            outline(body, color);
        }
    }

    private static List<Vec3d> flight(Prediction p, Prediction prior, Vec3d position, float progress) {
        var nodes = p.path();
        if (!p.launched()) return prior == null ? nodes : interpolate(nodes, prior.path(), progress);
        // 仅预警时可能只保留末段，不能用直线把实体与末段跨接起来。
        boolean start = nodes.getFirst().equals(p.origin()) && !position.equals(p.origin());
        boolean end = prior != null && p.showsImpact();
        if (!start && !end) return nodes;
        var path = new ArrayList<Vec3d>(nodes.size() + 1);
        if (start) path.add(position);
        path.addAll(nodes);
        if (end) path.set(path.size() - 1, prior.impact().lerp(p.impact(), progress));
        return path;
    }

    static boolean connects(Prediction old, Prediction current) {
        if (old == null || old.id() != current.id() || !old.uuid().equals(current.uuid()) || old.kind() != current.kind()
                || old.source() != current.source() || old.direction().dotProduct(current.direction()) < 0.9
                || old.path().isEmpty() || current.path().isEmpty()
                || old.side() != current.side() || old.showsImpact() != current.showsImpact()
                || (old.arrival() == null) != (current.arrival() == null)
                || old.origin().squaredDistanceTo(current.origin()) > 16
                || old.path().getLast().squaredDistanceTo(current.path().getLast()) >= 4) return false;
        if (current.showsImpact() && current.side() != null
                && Math.abs(current.impact().subtract(old.impact()).dotProduct(Vec3d.of(current.side().getVector()))) > 1e-4) {
            return false;
        }
        return current.arrival() == null || old.arrival().getCenter().squaredDistanceTo(current.arrival().getCenter()) < 1;
    }

    void landing(AirLanding landing, float progress) {
        var course = footprint(landing.course(), progress);
        var action = footprint(landing.action(), progress);
        if (course != null && action != null && Math.abs(course.minY - action.minY) < 1e-4) {
            double x0 = Math.max(course.minX, action.minX), x1 = Math.min(course.maxX, action.maxX);
            double z0 = Math.max(course.minZ, action.minZ), z1 = Math.min(course.maxZ, action.maxZ);
            if (x1 > x0 && z1 > z0) {
                var shared = new Box(x0, course.minY, z0, x1, course.minY, z1);
                outside(course, shared, COURSE);
                outside(action, shared, ACTION);
                Vec3d a = corner(shared, 0), b = corner(shared, 1), c = corner(shared, 3), d = corner(shared, 2);
                faces.add(new Face(a, b, c, c, COURSE));
                faces.add(new Face(a, c, d, d, ACTION));
                return;
            }
        }
        if (course != null) fill(course, COURSE);
        if (action != null) fill(action, ACTION);
    }

    private static Box footprint(AirLanding.Mark mark, float progress) {
        return mark == null ? null : Box.of(mark.center(progress), mark.width(), 0, mark.width());
    }

    private void outside(Box face, Box shared, int color) {
        double y = face.minY;
        if (face.minX < shared.minX) fill(new Box(face.minX, y, face.minZ, shared.minX, y, face.maxZ), color);
        if (face.maxX > shared.maxX) fill(new Box(shared.maxX, y, face.minZ, face.maxX, y, face.maxZ), color);
        if (face.minZ < shared.minZ) fill(new Box(shared.minX, y, face.minZ, shared.maxX, y, shared.minZ), color);
        if (face.maxZ > shared.maxZ) fill(new Box(shared.minX, y, shared.maxZ, shared.maxX, y, face.maxZ), color);
    }

    void area(AimGuide.Area area, AimGuide.Kind kind, int color) {
        var box = area.bounds();
        if (kind == AimGuide.Kind.WATER || kind == AimGuide.Kind.WIND || kind == AimGuide.Kind.SNOW) {
            fill(box.offset(0, 0.025, 0), 0x80000000 | color & 0xFFFFFF);
            return;
        }
        strokes.add(new Stroke(List.of(corner(box, 0), corner(box, 1), corner(box, 3), corner(box, 2), corner(box, 0)),
                true, AimStyle.area(area, color)));
    }

    private void fill(Box box, int color) {
        faces.add(new Face(corner(box, 0), corner(box, 1), corner(box, 3), corner(box, 2), color));
    }

    private static Vec3d corner(Box box, int i) {
        return new Vec3d((i & 1) == 0 ? box.minX : box.maxX, (i & 4) == 0 ? box.minY : box.maxY,
                (i & 2) == 0 ? box.minZ : box.maxZ);
    }

    private void outline(Box box, int color) {
        var points = new Vec3d[8];
        for (int i = 0; i < 8; i++) {
            points[i] = corner(box, i);
            for (int bit = 1; bit <= 4; bit *= 2) {
                if ((i & bit) != 0) strokes.add(new Stroke(List.of(points[i - bit], points[i]), false, color));
            }
        }
    }

    private void impact(Vec3d point, Direction side, Vec3d direction, double radius, int color) {
        Vec3d normal = side == null ? direction : Vec3d.of(side.getVector());
        Vec3d axis = Math.abs(normal.y) > 0.99 ? new Vec3d(0, 0, 1) : new Vec3d(0, 1, 0);
        Vec3d u = axis.crossProduct(normal).normalize().multiply(radius);
        Vec3d v = normal.crossProduct(u);
        Vec3d center = point.add(normal.multiply(0.015));
        faces.add(new Face(center.subtract(u).subtract(v), center.add(u).subtract(v), center.add(u).add(v),
                center.subtract(u).add(v), 0x80000000 | color & 0xFFFFFF));
    }
}
