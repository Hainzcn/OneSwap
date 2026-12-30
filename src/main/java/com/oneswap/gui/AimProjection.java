package com.oneswap.gui;

import net.minecraft.client.render.GameRenderer;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;

/** 屏内使用原版投影。屏外沿准星到目标的方向裁到边缘，保留转向提示。 */
record AimProjection(int x, int y, boolean edge) {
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

    static AimProjection place(double dx, double dy, boolean behind, int width, int height) {
        if (width < 64 || height < 64 || !Double.isFinite(dx) || !Double.isFinite(dy)) {
            return null;
        }
        int cx = width / 2;
        int cy = height / 2;
        if (!behind && Math.abs(dx) < cx - 9 && Math.abs(dy) < cy - 9) {
            return new AimProjection(cx + (int) Math.round(dx), cy + (int) Math.round(dy), false);
        }
        if (Math.abs(dx) + Math.abs(dy) < 1e-6) {
            dx = 1;
        }
        int margin = dy > 0 ? Math.min(52, cy / 2) : 16;
        double scale = Math.max(Math.abs(dx) / (cx - 16), Math.abs(dy) / (cy - margin));
        return new AimProjection(cx + (int) Math.round(dx / scale), cy + (int) Math.round(dy / scale), true);
    }
}
