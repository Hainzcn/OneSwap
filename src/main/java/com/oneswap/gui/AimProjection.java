package com.oneswap.gui;

import com.oneswap.core.HudView;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4fc;
import org.joml.Vector4d;

/** 屏内使用原版投影。屏外沿准星到目标的方向裁到边缘，保留转向提示。 */
record AimProjection(float x, float y, boolean edge) {
    record Pixel(float x, float y) {
    }

    record World(Vec3d camera, Matrix4fc transform) {
        HudView.Point project(Vec3d position) {
            var delta = position.subtract(camera);
            var p = new Vector4d(delta.x, delta.y, delta.z, 1).mul(transform);
            if (p.w <= 1e-5) return new HudView.Point(p.x, -p.y, true);
            return new HudView.Point(p.x / p.w, -p.y / p.w, false);
        }
    }

    static AimProjection project(HudView view, Vec3d direction, int width, int height) {
        return project(view.project(direction), width, height);
    }

    static AimProjection project(HudView.Point pos, int width, int height) {
        return place(pos.x() * width / 2, pos.y() * height / 2, pos.behind(), width, height);
    }

    static Pixel pixel(HudView view, Vec3d direction, int width, int height) {
        return pixel(view.project(direction), width, height);
    }

    static Pixel pixel(HudView.Point pos, int width, int height) {
        if (pos.behind() || !Double.isFinite(pos.x()) || !Double.isFinite(pos.y())
                || Math.abs(pos.x()) > 3 || Math.abs(pos.y()) > 3) return null;
        return new Pixel((float) (width / 2 + pos.x() * width / 2), (float) (height / 2 + pos.y() * height / 2));
    }

    static float diameter(HudView view, Vec3d direction, double radius, int width, int height) {
        Vec3d rightAxis = direction.crossProduct(view.up()).normalize();
        Vec3d vertical = rightAxis.crossProduct(direction).normalize();
        var center = pixel(view, direction, width, height);
        var right = pixel(view, direction.add(rightAxis.multiply(radius)), width, height);
        var up = pixel(view, direction.add(vertical.multiply(radius)), width, height);
        if (center == null || right == null || up == null) return 0;
        float x = right.x - center.x, y = right.y - center.y;
        float u = up.x - center.x, v = up.y - center.y;
        float norm = Math.max(Math.abs(v) + Math.abs(y), Math.abs(x) + Math.abs(u));
        return norm > 0 ? 2 * Math.abs(x * v - u * y) / norm : 0;
    }

    static AimProjection place(double dx, double dy, boolean behind, int width, int height) {
        if (width < 64 || height < 64 || !Double.isFinite(dx) || !Double.isFinite(dy)) {
            return null;
        }
        int cx = width / 2;
        int cy = height / 2;
        if (!behind && Math.abs(dx) <= width * 0.5 && Math.abs(dy) <= height * 0.5) {
            return new AimProjection((float) (cx + dx), (float) (cy + dy), false);
        }
        if (Math.abs(dx) + Math.abs(dy) < 1e-6) {
            dx = 1;
        }
        int margin = dy > 0 ? Math.min(52, cy / 2) : 16;
        double scale = Math.max(Math.abs(dx) / (cx - 16), Math.abs(dy) / (cy - margin));
        return new AimProjection((float) (cx + dx / scale), (float) (cy + dy / scale), true);
    }
}
