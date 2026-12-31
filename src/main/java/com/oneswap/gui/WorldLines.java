package com.oneswap.gui;

import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4d;

import java.util.List;

/** 按投影后的累计弧长切分虚线，提交给原版线图层的端点仍处于相机相对世界空间。 */
final class WorldLines {
    enum Fade { NONE, CAMERA, DIRECT }
    record Stroke(List<Vec3d> points, boolean dashed, int color, Fade fade) {}
    record Vertex(Vec3d position, int color, float width) {}

    @FunctionalInterface
    interface Sink {
        void line(Vertex from, Vertex to, Vec3d tangent);
    }

    private static final double HIDDEN = 0.6;
    private static final double TRANSITION = 1;
    private static final double FULL = HIDDEN + TRANSITION;
    private static final float MAX_WIDTH = 8;

    private static final class Range {
        double start, end = 1;

        boolean keep(double a, double b) {
            if (a < 0 && b < 0) return false;
            if (a < 0) start = Math.max(start, a / (a - b));
            if (b < 0) end = Math.min(end, a / (a - b));
            return start < end;
        }
    }

    private record Segment(Vec3d a, Vec3d b, double w0, double w1, Vec3d tangent) {
        // 屏幕上的等分点对应不同的世界距离，需按齐次坐标 w 还原线段参数。
        Vec3d point(double fraction) {
            if (fraction <= 0) return a;
            if (fraction >= 1) return b;
            return a.lerp(b, fraction * w0 / ((1 - fraction) * w1 + fraction * w0));
        }
    }

    private final Vec3d camera, right, up;
    private final Matrix4fc transform;
    private final double halfWidth, halfHeight;
    private final double period, dash;

    WorldLines(Vec3d camera, Matrix4fc transform, int width, int height) {
        this.camera = camera;
        this.transform = transform;
        var inverse = new Matrix4f(transform).invert();
        right = new Vec3d(inverse.m00(), inverse.m01(), inverse.m02());
        up = new Vec3d(inverse.m10(), inverse.m11(), inverse.m12());
        halfWidth = width * 0.5;
        halfHeight = height * 0.5;
        double scale = Math.max(0.75, height / 1080.0);
        period = 15 * scale;
        dash = 10 * scale;
    }

    static float width(Vec3d point) {
        return (float) (1 + (MAX_WIDTH - 1) / (1 + point.lengthSquared() / 6.25));
    }

    void draw(Stroke stroke, Sink sink) {
        var points = stroke.points;
        if (points.size() < 2) return;
        var contact = stroke.fade == Fade.DIRECT ? points.getLast().subtract(camera) : null;
        var ink = new Ink(stroke, contact, sink);
        double phase = 0;
        Vec3d start = points.getFirst().subtract(camera);
        Vector4d a = clip(start);
        for (int i = 1; i < points.size(); i++) {
            Vec3d end = points.get(i).subtract(camera);
            Vector4d b = clip(end);
            phase = segment(start, end, a, b, phase, ink);
            start = end;
            a = b;
        }
    }

    private Vector4d clip(Vec3d p) {
        return new Vector4d(p.x, p.y, p.z, 1).mul(transform);
    }

    private double segment(Vec3d from, Vec3d to, Vector4d a, Vector4d b, double phase, Ink ink) {
        var depth = new Range();
        if (!depth.keep(a.w + a.z, b.w + b.z) || !depth.keep(a.w - a.z, b.w - b.z)) return 0;
        if (depth.start > 0 || depth.end < 1) {
            Vec3d original = from;
            from = original.lerp(to, depth.start);
            to = original.lerp(to, depth.end);
            a = clip(from);
            b = clip(to);
            if (depth.start > 0) phase = 0;
        }
        if (!(a.w > 0 && b.w > 0)) return 0;
        double x = a.x / a.w * halfWidth, y = a.y / a.w * halfHeight;
        double u = b.x / b.w * halfWidth, v = b.y / b.w * halfHeight;
        double length = Math.hypot(u - x, v - y);
        if (!Double.isFinite(length)) return 0;
        if (length < 1e-7) return phase;
        var screen = new Range();
        double w = halfWidth + MAX_WIDTH / 2, h = halfHeight + MAX_WIDTH / 2;
        boolean dashed = ink.stroke.dashed;
        double next = dashed ? (phase + length) % period : 0;
        if (!screen.keep(w + x, w + u) || !screen.keep(w - x, w - u)
                || !screen.keep(h + y, h + v) || !screen.keep(h - y, h - v)) return next;

        // 原版线顶点只用三个字节保存切向量。用视平面切线避免沿视线飞行时量化丢失方向。
        double dx = (u - x) / length * halfHeight / halfWidth, dy = (v - y) / length;
        var tangent = right.multiply(dx).add(up.multiply(dy)).normalize();
        var segment = new Segment(from, to, a.w, b.w, tangent);
        if (!dashed) {
            ink.emit(segment, screen.start, screen.end);
            return next;
        }
        double first = screen.start * length, visible = (screen.end - screen.start) * length;
        for (double at = -(phase + first) % period; at < visible; at += period) {
            double start = Math.max(0, at), end = Math.min(visible, at + dash);
            if (end - start > 1e-7) ink.emit(segment, (first + start) / length, (first + end) / length);
        }
        return next;
    }

    /** 虚线分段后再按世界距离裁剪和渐隐，隐藏部分仍占用原有的屏幕弧长。 */
    private record Ink(Stroke stroke, Vec3d contact, Sink sink) {
        void emit(Segment segment, double start, double end) {
            var a = segment.point(start);
            var b = segment.point(end);
            if (stroke.fade == Fade.NONE) {
                sink.line(vertex(a), vertex(b), segment.tangent);
                return;
            }
            var delta = b.subtract(a);
            double lengthSq = delta.lengthSquared();
            if (lengthSq < 1e-20) return;
            // 长线段可能两端均在相机外，球内的中段必须完整裁掉。
            double t = -a.dotProduct(delta) / lengthSq;
            double inside = HIDDEN * HIDDEN - a.lerp(b, t).lengthSquared();
            if (inside > 0) {
                double half = Math.sqrt(inside / lengthSq);
                if (t + half > 0 && t - half < 1) {
                    if (t > half) shade(a, a.lerp(b, t - half), segment.tangent);
                    if (t + half < 1) shade(a.lerp(b, t + half), b, segment.tangent);
                    return;
                }
            }
            shade(a, b, segment.tangent);
        }

        private void shade(Vec3d a, Vec3d b, Vec3d tangent) {
            double length = a.distanceTo(b);
            if (length > 0.125) {
                var mid = a.lerp(b, 0.5);
                double nearest = mid.length() - length * 0.5;
                if (nearest < FULL || length > 0.5 && nearest < 6
                        || contact != null && mid.distanceTo(contact) - length * 0.5 < TRANSITION) {
                    shade(a, mid, tangent);
                    shade(mid, b, tangent);
                    return;
                }
            }
            var first = vertex(a);
            var last = vertex(b);
            if ((first.color | last.color) >>> 24 != 0) sink.line(first, last, tangent);
        }

        private Vertex vertex(Vec3d point) {
            int color = stroke.color;
            if (stroke.fade != Fade.NONE) {
                double distance = point.length() - HIDDEN;
                if (contact != null) distance = Math.min(distance, point.distanceTo(contact));
                double t = Math.clamp(distance / TRANSITION, 0, 1);
                int alpha = (int) Math.round((color >>> 24) * t * t * (3 - 2 * t));
                color = alpha << 24 | color & 0xFFFFFF;
            }
            return new Vertex(point, color, width(point));
        }
    }
}
