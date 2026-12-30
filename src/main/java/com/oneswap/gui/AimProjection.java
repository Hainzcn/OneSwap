package com.oneswap.gui;

import com.oneswap.core.AimField;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;

/** 屏内使用原版投影。屏外沿准星到目标的方向裁到边缘，保留转向提示。 */
record AimProjection(float x, float y, boolean edge) {
    record Pixel(float x, float y) {
    }

    private record Offset(double x, double y, boolean behind) {
    }

    private static Offset offset(GameRenderer renderer, Vec3d direction, int width, int height) {
        var camera = renderer.getCamera();
        var local = direction.toVector3f().rotate(camera.getRotation().conjugate(new Quaternionf()));
        if (local.z >= -1e-5F) {
            return new Offset(local.x, -local.y, true);
        }
        Vec3d point = renderer.project(camera.getCameraPos().add(direction.multiply(32)));
        return new Offset(point.x * width / 2, -point.y * height / 2, false);
    }

    static AimProjection project(GameRenderer renderer, Vec3d direction, int width, int height) {
        var pos = offset(renderer, direction, width, height);
        return place(pos.x, pos.y, pos.behind, width, height);
    }

    static Pixel pixel(GameRenderer renderer, Vec3d direction, int width, int height) {
        var pos = offset(renderer, direction, width, height);
        if (pos.behind || !Double.isFinite(pos.x) || !Double.isFinite(pos.y)
                || Math.abs(pos.x) > 1.5 * width || Math.abs(pos.y) > 1.5 * height) {
            return null;
        }
        return new Pixel((float) (width / 2 + pos.x), (float) (height / 2 + pos.y));
    }

    static float secondaryWidth(GameRenderer renderer, Vec3d direction, double radius, int width, int height) {
        Vec3d up = new Vec3d(new org.joml.Vector3f(0, 1, 0).rotate(renderer.getCamera().getRotation()));
        var top = pixel(renderer, direction.add(up.multiply(radius)), width, height);
        var bottom = pixel(renderer, direction.subtract(up.multiply(radius)), width, height);
        return top == null || bottom == null ? 4 : Math.abs(top.y - bottom.y);
    }

    static float diameter(GameRenderer renderer, AimField field, int width, int height) {
        var center = pixel(renderer, field.recommendation(), width, height);
        var right = pixel(renderer, field.radiusRight(), width, height);
        var up = pixel(renderer, field.radiusUp(), width, height);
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
        if (!behind && Math.abs(dx) < cx - 9 && Math.abs(dy) < cy - 9) {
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
