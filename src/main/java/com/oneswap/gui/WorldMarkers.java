package com.oneswap.gui;

import com.oneswap.core.AirLanding;
import com.oneswap.gui.AimProjection.Pixel;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.Vec3d;

import java.util.function.Function;

/** 世界尺寸的几何标记按当前帧相机投影。重叠不改变标记的落脚位置。 */
final class WorldMarkers {
    private static final int COURSE = 0xFA51E5D6;
    private static final int ACTION = 0xFFFFA24C;
    private final DrawContext draw;
    private final Function<Vec3d, Pixel> project;

    WorldMarkers(DrawContext draw, Function<Vec3d, Pixel> project) {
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
