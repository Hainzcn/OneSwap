package com.oneswap.gui;

import com.oneswap.core.ProjectileForecast.Arrival;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

class WorldMarkersTest {
    @Test
    void squareIsPlanarAndCenteredOnTheExactFeetCoordinates() {
        var feet = new Vec3d(-1.75, 8.525, 3.13);
        Vec3d sum = Vec3d.ZERO;
        for (int i = 0; i < 4; i++) {
            var point = WorldMarkers.corner(feet, 0.6, i);
            assertEquals(feet.y, point.y);
            assertEquals(0.6, point.distanceTo(WorldMarkers.corner(feet, 0.6, (i + 1) % 4)), 1e-6);
            sum = sum.add(point);
        }
        assertEquals(0, sum.multiply(0.25).distanceTo(feet), 1e-8);
    }

    @Test
    void teleportOutlineHasTwelveEdgesAtTheActualBodyDimensions() {
        var box = new Box(1.5, 4, -3.25, 2.1, 5.8, -2.65);
        var arrival = new Arrival(box, null, 0xFF);
        assertEquals(new Vec3d(1.8, 4, -2.95), arrival.feet());
        var edges = new HashSet<Integer>();
        var degree = new int[8];
        for (int i = 0; i < 12; i++) {
            int a = WorldMarkers.start(i), b = WorldMarkers.end(i);
            assertTrue(edges.add(1 << a | 1 << b));
            degree[a]++;
            degree[b]++;
            assertEquals(i < 8 ? 0.6 : 1.8, arrival.corner(a).distanceTo(arrival.corner(b)), 1e-8);
        }
        for (int count : degree) assertEquals(3, count);
    }

    @Test
    void collisionRingIsParallelToEachSurfaceAndTrailThinsWithDistance() {
        var hit = new Vec3d(-1.3, 67, -2.3);
        for (var face : Direction.values()) {
            var normal = Vec3d.of(face.getVector());
            var center = WorldMarkers.onFace(hit, face, 0, 0);
            assertEquals(0.015, center.subtract(hit).dotProduct(normal), 1e-9);
            var radial = WorldMarkers.onFace(hit, face, 0.12, 0.16).subtract(center);
            assertEquals(0, radial.dotProduct(normal), 1e-9);
            assertEquals(0.2, radial.length(), 1e-9);
        }
        assertTrue(WorldMarkers.trailWidth(0) > WorldMarkers.trailWidth(10));
        assertTrue(WorldMarkers.trailWidth(10) > WorldMarkers.trailWidth(80));
        assertTrue(WorldMarkers.trailWidth(80) >= 0.8f);
    }

    @Test
    void bothColorsSurviveCoincidentLandings() {
        var course = new AimProjection.Pixel[4];
        Arrays.fill(course, new AimProjection.Pixel(50, 42));
        var action = course.clone();
        assertTrue(WorldMarkers.overlap(course, action));
        action[0] = new AimProjection.Pixel(52, 42);
        assertFalse(WorldMarkers.overlap(course, action));
        action[0] = null;
        assertFalse(WorldMarkers.overlap(course, action));
        assertFalse(WorldMarkers.overlap(null, action));
    }
}
