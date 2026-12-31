package com.oneswap.gui;

import com.oneswap.gui.WorldLines.Fade;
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
    private record Line(Vec3d start, Vec3d end, int color, int endColor, float first, float last) {}

    private static Vec3d point(double x, double y, double depth) {
        return new Vec3d(x * depth / (960 * VIEW.m00()), y * depth / (540 * VIEW.m11()), -depth);
    }

    private static Vec3d screen(Vec3d p) {
        var q = new Vector4d(p.x, p.y, p.z, 1).mul(VIEW);
        return new Vec3d(q.x * 960 / q.w, q.y * 540 / q.w, 0);
    }

    private static List<Line> draw(WorldLines lines, boolean dashed, Vec3d... points) {
        return draw(lines, dashed, Fade.NONE, points);
    }

    private static List<Line> draw(WorldLines lines, boolean dashed, Fade fade, Vec3d... points) {
        var result = new ArrayList<Line>();
        lines.draw(new WorldLines.Stroke(List.of(points), dashed, COLOR, fade), (a, b, dir) ->
                result.add(new Line(a.position(), b.position(), a.color(), b.color(), a.width(), b.width())));
        return result;
    }

    @Test
    void equalScreenGapsSurviveLargeDepthChangesAndReverseDirection() {
        for (double depth : new double[]{0.1, 12, 240}) {
            var a = point(-90, -120, depth);
            var b = point(90, 120, 20);
            var marks = draw(LINES, true, a, b);
            assertEquals(20, marks.size());
            for (int i = 0; i < marks.size(); i++) {
                var dash = marks.get(i);
                assertEquals(COLOR, dash.color());
                assertEquals(15 * i, screen(a).distanceTo(screen(dash.start())), 1e-6);
                assertEquals(10, screen(dash.start()).distanceTo(screen(dash.end())), 1e-6);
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
        assertEquals(20, ink, 1e-6);
        assertEquals(3, screen(marks.getLast().start()).y, 1e-6);
        assertEquals(13, screen(marks.getLast().end()).y, 1e-6);
    }

    @Test
    void clippingKeepsVisibleMiddleAndCountsHiddenDistanceWithoutEmittingOffscreenDashes() {
        var a = point(-100003, 5, 4);
        var b = point(100003, 5, 4);
        var lines = draw(LINES, false, a, b);
        assertEquals(1, lines.size());
        assertEquals(-964, screen(lines.getFirst().start()).x, 1e-6);
        assertEquals(964, screen(lines.getFirst().end()).x, 1e-6);
        var dashes = draw(LINES, true, a, point(-2000, 5, 4), b);
        assertTrue(dashes.size() >= 128 && dashes.size() <= 130);
        assertEquals(-964, screen(dashes.getFirst().start()).x, 1e-6);
        assertEquals(-963, screen(dashes.getFirst().end()).x, 1e-6);
        assertEquals(-958, screen(dashes.get(1).start()).x, 1e-6);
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
    void cameraOffsetIsSubtractedBeforeFloatConversionAndWidthFollowsPhysicalDistance() {
        var camera = new Vec3d(29_000_000, 120, -28_000_000);
        var near = new Vec3d(0.003, 0, -0.1);
        var far = new Vec3d(-0.02, 0.1, -96);
        var lines = new WorldLines(camera, VIEW, 1920, 1080);
        var line = draw(lines, false, camera.add(near), camera.add(far)).getFirst();
        assertEquals(0, line.start().distanceTo(near), 1e-8);
        assertEquals(0, line.end().distanceTo(far), 1e-8);
        assertEquals(8, line.first(), 0.02);
        assertEquals(1.29, WorldLines.width(new Vec3d(0, 0, -12)), 0.01);
        assertEquals(1, line.last(), 0.02);
        assertEquals(1, WorldLines.width(far), 0.01);
        var large = new WorldLines(camera, VIEW, 3840, 2160);
        assertEquals(line.first(), WorldLines.width(near), 1e-6);
        assertEquals(draw(lines, true, camera.add(near), camera.add(far)).size(),
                draw(large, true, camera.add(near), camera.add(far)).size());
    }

    @Test
    void bothLineStylesFadeAtWorldDistancesAndKeepTheProjectedDashPhase() {
        var hidden = point(0, 0, 0.3);
        var edge = point(1, 0, 1).normalize().multiply(0.6);
        var half = point(5, 0, 1).normalize().multiply(1.1);
        var full = point(9, 0, 1).normalize().multiply(1.6);
        var far = point(88, 0, 10);
        for (boolean dashed : new boolean[]{false, true}) {
            assertTrue(draw(LINES, dashed, Fade.CAMERA, hidden, edge).isEmpty());
            var lines = draw(LINES, dashed, Fade.CAMERA, hidden, edge, half, full, far);
            assertEquals(0, lines.getFirst().color() >>> 24);
            assertEquals(0xDC, lines.getLast().endColor() >>> 24);
            var midpoint = lines.stream().filter(l -> l.end().equals(half)).findFirst().orElseThrow();
            assertEquals(0x6EFFE9B4, midpoint.endColor());
            assertEquals(0, lines.getFirst().start().distanceTo(edge), 1e-8);
            assertTrue(lines.stream().anyMatch(l -> l.end().equals(full) && l.endColor() == COLOR));
            double ink = 0;
            for (var line : lines) {
                double start = screen(line.start()).x, end = screen(line.end()).x;
                ink += end - start;
                assertTrue(start >= 1 - 1e-7);
                assertTrue(line.first() > line.last());
                assertEquals(WorldLines.width(line.start()), line.first());
                assertEquals(WorldLines.width(line.end()), line.last());
                if (dashed) {
                    double base = Math.floor((start + 1e-6) / 15) * 15;
                    assertTrue(end <= base + 10 + 1e-6);
                }
            }
            assertEquals(dashed ? 59 : 87, ink, 1e-6);
        }
        assertEquals(8, WorldLines.width(Vec3d.ZERO));
        assertTrue(WorldLines.width(full) > 5);
        assertEquals(4.5, WorldLines.width(new Vec3d(0, 0, -2.5)));
        assertEquals(1.11, WorldLines.width(new Vec3d(0, 0, -20)), 0.01);
        assertFalse(draw(LINES, false, Fade.NONE, hidden, edge).isEmpty());
    }

    @Test
    void segmentCrossingTheCameraSphereKeepsBothSidesWithoutBridgingTheCenter() {
        var left = new Vec3d(-0.75, 0, -0.5);
        var right = new Vec3d(0.75, 0, -0.5);
        for (boolean dashed : new boolean[]{false, true}) {
            var lines = draw(LINES, dashed, Fade.CAMERA, left, right);
            assertEquals(0, left.distanceTo(lines.getFirst().start()), 1e-8);
            assertTrue(lines.getLast().end().x > 0.74);
            for (var line : lines) {
                assertTrue(line.start().x * line.end().x > 0);
                assertTrue(line.start().length() >= 0.6 - 1e-8);
                assertTrue(line.end().length() >= 0.6 - 1e-8);
            }
            if (!dashed) {
                assertTrue(lines.stream().anyMatch(l -> Math.abs(l.start().length() - 0.6) < 1e-8 && l.color() >>> 24 == 0));
                assertTrue(lines.stream().anyMatch(l -> Math.abs(l.end().length() - 0.6) < 1e-8 && l.endColor() >>> 24 == 0));
            }
        }
    }

    @Test
    void directHitsFadeToTheTrueContactEvenWhenTheCameraIsElsewhere() {
        var hit = new Vec3d(0, 0, -8);
        var from = hit.add(-1.5, 0, 0);
        var mid = hit.add(-0.5, 0, 0);
        var lines = draw(LINES, false, Fade.DIRECT, from, mid, hit);
        assertEquals(COLOR, lines.getFirst().color());
        assertEquals(0x6E, lines.stream().filter(l -> l.end().equals(mid)).findFirst().orElseThrow().endColor() >>> 24);
        assertEquals(hit, lines.getLast().end());
        assertEquals(0, lines.getLast().endColor() >>> 24);
        for (var l : lines) assertTrue((l.color() >>> 24) >= (l.endColor() >>> 24));
        assertEquals(COLOR, draw(LINES, false, Fade.CAMERA, from, hit).getLast().endColor());
    }

    @Test
    void nearlyHeadOnDashesRemainVisibleFromTheShooterThroughTheLastVisibleSegment() {
        var origin = new Vec3d(0, -0.1, -15);
        var contact = new Vec3d(0, -0.6, -0.6);
        var path = new Vec3d[]{origin, new Vec3d(0, -0.1, -12), new Vec3d(0, -0.15, -9),
                new Vec3d(0, -0.25, -6), new Vec3d(0, -0.4, -3), contact};
        var dashes = draw(LINES, true, Fade.DIRECT, path);
        assertEquals(origin, dashes.getFirst().start());
        assertEquals(COLOR, dashes.getFirst().color());
        assertTrue(dashes.getLast().end().distanceTo(contact) < 0.1);
        assertTrue((dashes.getLast().endColor() >>> 24) < 5);
        assertTrue(dashes.stream().anyMatch(l -> l.start().z > -6 && l.end().z < -3));
        assertTrue(dashes.stream().anyMatch(l -> l.start().z > -3 && l.end().z < -1));
        for (var line : dashes) {
            double start = screen(origin).y - screen(line.start()).y;
            double end = screen(origin).y - screen(line.end()).y;
            assertTrue(end > start);
            assertTrue(end <= Math.floor((start + 1e-6) / 15) * 15 + 10 + 1e-6);
        }
    }
}
