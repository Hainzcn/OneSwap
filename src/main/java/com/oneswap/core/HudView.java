package com.oneswap.core;

import com.oneswap.mixin.GameRendererAccessor;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/** 一次采集或一帧绘制共享同一相机基向量及动态视场。投影坐标以屏幕中心为原点，向下为正。 */
public final class HudView {
    private final Vec3d origin, right, up, forward;
    private final double scaleX, scaleY;

    HudView(Vec3d origin, Quaternionfc rotation, double scaleX, double scaleY) {
        this.origin = origin;
        right = new Vec3d(new Vector3f(1, 0, 0).rotate(rotation));
        up = new Vec3d(new Vector3f(0, 1, 0).rotate(rotation));
        forward = new Vec3d(new Vector3f(0, 0, -1).rotate(rotation));
        this.scaleX = scaleX;
        this.scaleY = scaleY;
    }

    public static HudView capture(GameRenderer renderer) {
        var camera = renderer.getCamera();
        float fov = ((GameRendererAccessor) renderer).oneswap$getFov(camera, camera.getLastTickProgress(), true);
        var projection = renderer.getBasicProjectionMatrix(fov);
        return new HudView(camera.getCameraPos(), camera.getRotation(), projection.m00(), projection.m11());
    }

    public Vec3d origin() { return origin; }
    public Vec3d up() { return up; }

    /** 右方为零，正前方在屏幕上方。俯仰不改变地平方位。 */
    public double bearing(Vec3d delta) {
        if (delta.horizontalLengthSquared() < 1e-10) return delta.y >= 0 ? -Math.PI / 2 : Math.PI / 2;
        return Math.atan2(delta.z * right.x - delta.x * right.z, delta.x * right.x + delta.z * right.z);
    }

    public record Point(double x, double y, boolean behind) {}

    public Point project(Vec3d direction) {
        double depth = direction.dotProduct(forward);
        double x = direction.dotProduct(right), y = -direction.dotProduct(up);
        if (depth <= 1e-5) return new Point(x, y, true);
        return new Point(x * scaleX / depth, y * scaleY / depth, false);
    }

    /** 采集时保留箱体与小幅转向余量，绘制时再用当前帧的插值位置严格裁剪。 */
    boolean intersects(Box box, int percent) {
        Vec3d offset = box.getCenter().subtract(origin);
        double depth = offset.dotProduct(forward);
        double x = box.getLengthX(), y = box.getLengthY(), z = box.getLengthZ();
        double radius = 0.5 * Math.sqrt(x * x + y * y + z * z);
        double edge = (depth + radius) * (percent / 100.0 + 0.04);
        return depth + radius > 0 && (Math.abs(offset.dotProduct(right)) - radius) * scaleX <= edge
                && (Math.abs(offset.dotProduct(up)) - radius) * scaleY <= edge;
    }
}
