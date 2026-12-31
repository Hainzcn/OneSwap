package com.oneswap.gui;

import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector4d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorldLinesTest {
    private static final Matrix4f VIEW = new Matrix4f().perspective((float) (Math.PI / 2), 16f / 9, 0.05f, 1000);
    private static final int COLOR = 0xDCFFE9B4;
    private static final WorldLines LINES = new WorldLines(Vec3d.ZERO, VIEW, 1920, 1080);
    private record Line(Vec3d start, Vec3d end, int color, float first, float last) {}

    private static Vec3d point(double x, double y, double depth) {
        return new Vec3d(x * depth / (960 * VIEW.m00()), y * depth / (540 * VIEW.m11()), -depth);
    }

    private static Vec3d screen(Vec3d p) {
        var q = new Vector4d(p.x, p.y, p.z, 1).mul(VIEW);
        return new Vec3d(q.x * 960 / q.w, q.y * 540 / q.w, 0);
    }

    private static List<Line> draw(WorldLines lines, boolean dashed, Vec3d... points) {
        var result = new ArrayList<Line>();
        lines.draw(List.of(points), dashed, COLOR, (a, b, dir, c, w, v) -> result.add(new Line(a, b, c, w, v)));
        return result;
    }

    @Test
    void equalScreenGapsSurviveLargeDepthChangesAndReverseDirection() {
        for (double depth : new double[]{0.1, 12, 240}) {
            var a = point(-60, -80, depth);
            var b = point(60, 80, 20);
            var marks = draw(LINES, true, a, b);
            assertEquals(20, marks.size());
            for (int i = 0; i < marks.size(); i++) {
                var dash = marks.get(i);
                assertEquals(COLOR, dash.color());
                assertEquals(10 * i, screen(a).distanceTo(screen(dash.start())), 1e-6);
                assertEquals(6, screen(dash.start()).distanceTo(screen(dash.end())), 1e-6);
                assertEquals(0, dash.end().subtract(a).crossProduct(b.subtract(a)).length(), 1e-7);
            }
            var solid = draw(LINES, false, a, b);
            assertEquals(1, solid.size());
            assertEquals(a, solid.getFirst().start());
            assertEquals(b, solid.getFirst().end());
        }
    }

    @Test
    void phaseCarriesAcrossSubpixelSegmentsBendsAndRepeatedVertices() {
        var path = new ArrayList<Vec3d>();
        for (int i = 0; i <= 48; i++) path.add(point(i * 0.25, 0, 3));
        path.add(path.getLast());
        path.add(point(12, 18, 15));
        var marks = draw(LINES, true, path.toArray(Vec3d[]::new));
        double ink = marks.stream().mapToDouble(d -> screen(d.start()).distanceTo(screen(d.end()))).sum();
        assertEquals(18, ink, 1e-6);
        assertEquals(8, screen(marks.getLast().start()).y, 1e-6);
        assertEquals(14, screen(marks.getLast().end()).y, 1e-6);
    }

    @Test
    void clippingKeepsVisibleMiddleAndCountsHiddenDistanceWithoutEmittingOffscreenDashes() {
        var a = point(-100003, 5, 4);
        var b = point(100003, 5, 4);
        var lines = draw(LINES, false, a, b);
        assertEquals(1, lines.size());
        assertEquals(-961, screen(lines.getFirst().start()).x, 1e-6);
        assertEquals(961, screen(lines.getFirst().end()).x, 1e-6);
        var dashes = draw(LINES, true, a, point(-2000, 5, 4), b);
        assertTrue(dashes.size() >= 192 && dashes.size() <= 193);
        assertEquals(-961, screen(dashes.getFirst().start()).x, 1e-6);
        assertEquals(-957, screen(dashes.getFirst().end()).x, 1e-6);
        assertEquals(-953, screen(dashes.get(1).start()).x, 1e-6);
        assertTrue(draw(LINES, true, point(1200, -20, 4), point(1000, 50, 1)).isEmpty());
    }

    @Test
    void nearAndFarPlanesClipBeforeThePerspectiveDivide() {
        var front = new Vec3d(0.1, 0, -2);
        var behind = new Vec3d(-0.05, 0, 0.5);
        for (boolean reverse : new boolean[]{true, false}) {
            var lines = draw(LINES, false, reverse ? front : behind, reverse ? behind : front);
            assertEquals(1, lines.size());
            var clipped = reverse ? lines.getFirst().end() : lines.getFirst().start();
            assertEquals(-0.05, clipped.z, 1e-6);
            var visible = draw(LINES, true, reverse ? front : behind, reverse ? behind : front);
            assertFalse(visible.isEmpty());
            for (var edge : visible) {
                assertTrue(edge.start().z <= -0.04999 && edge.end().z <= -0.04999);
                assertTrue(Double.isFinite(edge.end().x));
            }
        }
        assertEquals(1, draw(LINES, false, front, new Vec3d(-5, 1, -2000)).size());
        assertTrue(draw(LINES, true, behind, Vec3d.ZERO).isEmpty());
        assertTrue(draw(LINES, false, front, front).isEmpty());
        assertTrue(draw(LINES, true, front, new Vec3d(Double.NaN, 0, -1)).isEmpty());
    }

    @Test
    void cameraOffsetIsSubtractedBeforeFloatConversionAndWidthHasAMildFalloff() {
        var camera = new Vec3d(29_000_000, 120, -28_000_000);
        var near = new Vec3d(0.003, 0, -0.1);
        var far = new Vec3d(-0.02, 0.1, -96);
        var lines = new WorldLines(camera, VIEW, 1920, 1080);
        var line = draw(lines, false, camera.add(near), camera.add(far)).getFirst();
        assertEquals(0, line.start().distanceTo(near), 1e-8);
        assertEquals(0, line.end().distanceTo(far), 1e-8);
        assertEquals(1.8, line.first(), 0.001);
        assertEquals(1.4, lines.width(new Vec3d(0, 0, -12)), 0.001);
        assertEquals(1, line.last(), 0.02);
        assertEquals(1, new WorldLines(camera, VIEW, 1280, 720).width(far), 1e-6);
        var large = new WorldLines(camera, VIEW, 3840, 2160);
        assertEquals(2 * line.first(), large.width(near), 1e-6);
        assertEquals(draw(lines, true, camera.add(near), camera.add(far)).size(),
                draw(large, true, camera.add(near), camera.add(far)).size());
    }
}
