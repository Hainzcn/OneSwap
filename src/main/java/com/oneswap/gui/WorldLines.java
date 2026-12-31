package com.oneswap.gui;

import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4d;

import java.util.List;

/** 按投影后的累计弧长切分虚线，提交给原版线图层的端点仍处于相机相对世界空间。 */
final class WorldLines {
    @FunctionalInterface
    interface Sink {
        void line(Vec3d from, Vec3d to, Vec3d tangent, int color, float startWidth, float endWidth);
    }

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
    private final float scale;
    private final double period, dash;

    WorldLines(Vec3d camera, Matrix4fc transform, int width, int height) {
        this.camera = camera;
        this.transform = transform;
        var inverse = new Matrix4f(transform).invert();
        right = new Vec3d(inverse.m00(), inverse.m01(), inverse.m02());
        up = new Vec3d(inverse.m10(), inverse.m11(), inverse.m12());
        halfWidth = width * 0.5;
        halfHeight = height * 0.5;
        scale = Math.max(0.75f, height / 1080f);
        period = 10 * scale;
        dash = 6 * scale;
    }

    float width(Vec3d point) {
        return Math.max(1, (float) (scale * (1 + 0.8 / (1 + point.lengthSquared() / 144))));
    }

    void draw(List<Vec3d> points, boolean dashed, int color, Sink sink) {
        if (points.size() < 2) return;
        double phase = 0;
        Vec3d start = points.getFirst().subtract(camera);
        Vector4d a = clip(start);
        for (int i = 1; i < points.size(); i++) {
            Vec3d end = points.get(i).subtract(camera);
            Vector4d b = clip(end);
            phase = segment(start, end, a, b, phase, dashed, color, sink);
            start = end;
            a = b;
        }
    }

    private Vector4d clip(Vec3d p) {
        return new Vector4d(p.x, p.y, p.z, 1).mul(transform);
    }

    private double segment(Vec3d from, Vec3d to, Vector4d a, Vector4d b, double phase,
                           boolean dashed, int color, Sink sink) {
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
        double w = halfWidth + scale, h = halfHeight + scale;
        double next = dashed ? (phase + length) % period : 0;
        if (!screen.keep(w + x, w + u) || !screen.keep(w - x, w - u)
                || !screen.keep(h + y, h + v) || !screen.keep(h - y, h - v)) return next;

        // 原版线顶点只用三个字节保存切向量。用视平面切线避免沿视线飞行时量化丢失方向。
        double dx = (u - x) / length * halfHeight / halfWidth, dy = (v - y) / length;
        var tangent = right.multiply(dx).add(up.multiply(dy)).normalize();
        var segment = new Segment(from, to, a.w, b.w, tangent);
        if (!dashed) {
            emit(segment, screen.start, screen.end, color, sink);
            return next;
        }
        double first = screen.start * length, visible = (screen.end - screen.start) * length;
        for (double at = -(phase + first) % period; at < visible; at += period) {
            double start = Math.max(0, at), end = Math.min(visible, at + dash);
            if (end - start > 1e-7) emit(segment, (first + start) / length, (first + end) / length, color, sink);
        }
        return next;
    }

    private void emit(Segment segment, double start, double end, int color, Sink sink) {
        Vec3d a = segment.point(start), b = segment.point(end);
        sink.line(a, b, segment.tangent, color, width(a), width(b));
    }
}
