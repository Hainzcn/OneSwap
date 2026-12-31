package com.oneswap.gui;

import com.oneswap.core.AirLanding;
import com.oneswap.core.ProjectileForecast;
import com.oneswap.core.ProjectileForecast.Arrival;
import com.oneswap.core.ProjectileForecast.Prediction;
import com.oneswap.gui.AimProjection.Pixel;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.function.Function;

/** 世界尺寸的几何标记按当前帧相机投影。重叠不改变标记的落脚位置。 */
final class WorldMarkers {
    private static final int COURSE = 0xFA51E5D6;
    private static final int ACTION = 0xFFFFA24C;
    private static final int RING_STEPS = 24;
    private final Vec3d camera;
    private final DrawContext draw;
    private final Function<Vec3d, Pixel> project;

    WorldMarkers(DrawContext draw, Vec3d camera, Function<Vec3d, Pixel> project) {
        this.camera = camera;
        this.draw = draw;
        this.project = project;
    }

    void landing(AirLanding landing, float progress) {
        var course = footprint(landing.course(), progress);
        var action = footprint(landing.action(), progress);
        if (overlap(course, action)) {
            for (int i = 0; i < 4; i++) {
                var a = course[i];
                var b = action[i];
                int next = (i + 1) % 4;
                line(a, middle(a, course[next]), COURSE, 1.3f);
                line(middle(b, action[next]), action[next], ACTION, 1.3f);
            }
        } else {
            if (course != null) outline(course, COURSE);
            if (action != null) outline(action, ACTION);
        }
    }

    private Pixel[] footprint(AirLanding.Mark mark, float progress) {
        if (mark == null) return null;
        return face(mark.center(progress), mark.width());
    }

    private Pixel[] face(Vec3d center, double width) {
        var points = new Pixel[4];
        for (int i = 0; i < 4; i++) points[i] = project.apply(corner(center, width, i));
        return points;
    }

    static Vec3d corner(Vec3d center, double width, int index) {
        double r = width * 0.5;
        return center.add(index == 0 || index == 3 ? -r : r, 0, index < 2 ? -r : r);
    }

    static boolean overlap(Pixel[] a, Pixel[] b) {
        if (a == null || b == null) return false;
        for (int i = 0; i < 4; i++) {
            if (a[i] == null || b[i] == null || Math.hypot(a[i].x() - b[i].x(), a[i].y() - b[i].y()) > 1.5) return false;
        }
        return true;
    }

    private static Pixel middle(Pixel a, Pixel b) {
        return new Pixel((a.x() + b.x()) * 0.5f, (a.y() + b.y()) * 0.5f);
    }

    private void outline(Pixel[] face, int color) {
        for (int i = 0; i < 4; i++) line(face[i], face[(i + 1) % 4], color, 1.3f);
    }

    void pearl(Prediction p, Prediction previous, float progress) {
        int color = p.source() == ProjectileForecast.Source.SELF ? 0xCF94FF : 0xFF86BD;
        var nodes = p.path();
        if (nodes.isEmpty()) return;
        boolean blend = connects(previous, p);
        Vec3d end = nodes.getFirst();
        Pixel prior = null;
        for (int i = 0; i < nodes.size(); i++) {
            end = nodes.get(i);
            if (blend) {
                var old = previous.path();
                int index = i == nodes.size() - 1 ? old.size() - 1 : Math.min(i, old.size() - 1);
                end = old.get(index).lerp(end, progress);
            }
            Pixel point = project.apply(end);
            if (point != null) {
                float size = trailWidth(camera.distanceTo(end));
                line(prior, point, 0xDC000000 | color, size);
                if (i > 0 && i % 3 == 0 && i < nodes.size() - 1) {
                    var matrix = draw.getMatrices();
                    matrix.pushMatrix();
                    matrix.translate(point.x(), point.y());
                    matrix.rotate((float) Math.PI / 4);
                    matrix.scale(size, size);
                    draw.fill(-1, -1, 1, 1, 0xFFF6E4FF);
                    matrix.popMatrix();
                }
            }
            prior = point;
        }
        if (!p.showsImpact()) return;
        if (p.arrival() != null) {
            var body = p.arrival();
            Vec3d shift = blend ? previous.arrival().feet().subtract(body.feet()).multiply(1 - progress) : Vec3d.ZERO;
            arrival(body, shift, color);
        }
        impact(end, p.side(), color);
    }

    static float trailWidth(double distance) {
        return (float) Math.clamp(0.8 + 6 / Math.max(1, distance), 0.8, 2.4);
    }

    static boolean connects(Prediction old, Prediction current) {
        if (old == null || old.path().isEmpty() || current.path().isEmpty()
                || old.side() != current.side() || old.showsImpact() != current.showsImpact()
                || (old.arrival() == null) != (current.arrival() == null)
                || old.origin().squaredDistanceTo(current.origin()) > 16
                || old.path().getLast().squaredDistanceTo(current.path().getLast()) >= 4) return false;
        if (current.showsImpact() && current.side() != null
                && Math.abs(current.impact().subtract(old.impact()).dotProduct(Vec3d.of(current.side().getVector()))) > 1e-4) {
            return false;
        }
        return current.arrival() == null || old.arrival().feet().squaredDistanceTo(current.arrival().feet()) < 1;
    }

    static Vec3d onFace(Vec3d point, Direction side, double a, double b) {
        Vec3d center = point.add(Vec3d.of(side.getVector()).multiply(0.015));
        return switch (side.getAxis()) {
            case X -> center.add(0, a, b);
            case Y -> center.add(a, 0, b);
            case Z -> center.add(a, b, 0);
        };
    }

    private void impact(Vec3d point, Direction side, int color) {
        int bright = 0xFF000000 | color;
        if (side == null) {
            var p = project.apply(point);
            if (p == null) return;
            for (int d : new int[]{-3, 3}) {
                line(new Pixel(p.x() - 3, p.y() - d), new Pixel(p.x() + 3, p.y() + d), bright, 1.2f);
            }
            return;
        }
        Pixel last = null;
        for (int i = 0; i <= RING_STEPS; i++) {
            double a = 2 * Math.PI * i / RING_STEPS;
            Pixel next = project.apply(onFace(point, side, 0.27 * Math.cos(a), 0.27 * Math.sin(a)));
            line(last, next, bright, 1.25f);
            last = next;
        }
        line(project.apply(onFace(point, side, -0.14, 0)), project.apply(onFace(point, side, 0.14, 0)), 0xFFFFF5FF, 1.1f);
        line(project.apply(onFace(point, side, 0, -0.14)), project.apply(onFace(point, side, 0, 0.14)), 0xFFFFF5FF, 1.1f);
    }

    static int start(int edge) {
        return edge < 8 ? edge : edge - 8;
    }

    static int end(int edge) {
        return edge < 8 ? (edge & 4) | ((edge + 1) & 3) : edge - 4;
    }

    private void arrival(Arrival arrival, Vec3d shift, int color) {
        Pixel[] corners = new Pixel[8];
        Vec3d[] vertices = new Vec3d[8];
        for (int i = 0; i < 8; i++) {
            vertices[i] = arrival.corner(i).add(shift);
            if ((arrival.visible() & 1 << i) != 0) corners[i] = project.apply(vertices[i]);
        }
        if (arrival.ground() != null) {
            var top = arrival.feet().add(shift);
            var ground = arrival.ground().add(shift.x, 0, shift.z);
            int steps = Math.clamp((int) Math.ceil(top.distanceTo(ground) / 0.22), 1, 32);
            for (int i = 0; i < steps; i++) {
                line(project.apply(top.lerp(ground, (double) i / steps)),
                        project.apply(top.lerp(ground, (i + 0.55) / steps)), 0xA8000000 | color, 1);
            }
            outline(face(ground, arrival.body().getLengthX()), 0xB0000000 | color);
        }
        fillBase(corners, 0x34000000 | color);
        double center = camera.squaredDistanceTo(arrival.body().getCenter().add(shift));
        for (int pass = 0; pass < 2; pass++) {
            for (int edge = 0; edge < 12; edge++) {
                int a = start(edge), b = end(edge);
                boolean near = camera.squaredDistanceTo(vertices[a].lerp(vertices[b], 0.5)) <= center;
                if (near != (pass == 1)) continue;
                int alpha = edge < 4 ? 0xFF : near ? 0xE0 : 0x88;
                line(corners[a], corners[b], alpha << 24 | color, edge < 4 ? 1.5f : near ? 1.15f : 0.85f);
            }
        }
    }

    private void fillBase(Pixel[] corners, int tint) {
        for (int i = 0; i < 4; i++) if (corners[i] == null) return;
        float top = Float.MAX_VALUE, bottom = -Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            top = Math.min(top, corners[i].y());
            bottom = Math.max(bottom, corners[i].y());
        }
        int end = Math.min(draw.getScaledWindowHeight(), Math.round(bottom));
        for (int y = Math.max(0, Math.round(top)); y < end; y++) {
            float row = y + 0.5f;
            float left = Float.MAX_VALUE, right = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                Pixel a = corners[i], b = corners[(i + 1) % 4];
                if ((a.y() > row) == (b.y() > row)) continue;
                float x = a.x() + (b.x() - a.x()) * (row - a.y()) / (b.y() - a.y());
                left = Math.min(left, x);
                right = Math.max(right, x);
            }
            if (right > left) draw.fill(Math.round(left), y, Math.round(right), y + 1, tint);
        }
    }

    private void line(Pixel a, Pixel b, int color, float thickness) {
        if (a == null || b == null) return;
        float x = b.x() - a.x(), y = b.y() - a.y();
        float length = (float) Math.hypot(x, y);
        if (length < 0.01f) return;
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(a.x(), a.y());
        matrix.rotate((float) Math.atan2(y, x));
        matrix.scale(length, thickness * 0.5f);
        draw.fill(0, -2, 1, 2, 0x78091620);
        draw.fill(0, -1, 1, 1, color);
        matrix.popMatrix();
    }
}
