package com.oneswap.gui;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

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
