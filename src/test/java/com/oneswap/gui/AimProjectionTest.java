package com.oneswap.gui;

import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AimProjectionTest {
    @Test
    void heatNeverNormalizesAnUnreliablePeakToRed() {
        assertEquals(0, HeatTextures.color(0));
        int low = HeatTextures.color(0.12), high = HeatTextures.color(0.9);
        assertTrue((low >>> 24) < (high >>> 24));
        assertTrue((low >> 8 & 255) > (high >> 8 & 255));
        assertEquals(255, HeatTextures.color(1) >>> 24);
    }

    @Test
    void centeredAndVisiblePointsUseExactPixels() {
        assertEquals(new AimProjection(160, 90, false), AimProjection.place(0, 0, false, 321, 181));
        assertEquals(new AimProjection(134, 94, false), AimProjection.place(-26, 4, false, 320, 180));
    }

    @Test
    void hudWorldPointsUseTheRenderProjectionAcrossGuiScalesAndLargeWorldCoordinates() {
        var camera = new Vec3d(28_500_000, 128, -27_500_000);
        var matrix = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9, 0.05f, 512)
                .translate(0.08f, -0.04f, 0.01f).rotateZ(0.09f).rotateY(-0.2f);
        var view = new AimProjection.World(camera, matrix);
        var world = camera.add(0.2, -0.1, -9);
        var expected = new Vector3d(0.2, -0.1, -9).mulProject(matrix);
        for (int scale : new int[]{1, 2, 3, 4}) {
            var projected = view.project(world);
            var pixel = AimProjection.pixel(projected, 1920 / scale, 1080 / scale);
            var bearing = AimProjection.project(projected, 1920 / scale, 1080 / scale);
            assertFalse(bearing.edge());
            assertEquals(pixel.x(), bearing.x());
            assertEquals(pixel.y(), bearing.y());
            assertEquals((1 + expected.x) * 960, pixel.x() * scale, 0.0002);
            assertEquals((1 - expected.y) * 540, pixel.y() * scale, 0.0002);
        }
        var rear = view.project(camera.add(-1, 0, 3));
        assertTrue(rear.behind());
        assertNull(AimProjection.pixel(rear, 640, 360));
        assertTrue(AimProjection.project(rear, 640, 360).edge());
    }

    @Test
    void rearDirectionsAndOffscreenPointsKeepBearingAndAvoidHotbar() {
        assertEquals(new AimProjection(16, 90, true), AimProjection.place(-1, 0, true, 320, 180));
        assertEquals(new AimProjection(160, 16, true), AimProjection.place(0, -1, true, 320, 180));
        assertEquals(new AimProjection(205, 135, true), AimProjection.place(250, 250, false, 320, 180));
        assertEquals(new AimProjection(304, 90, true), AimProjection.place(0, 0, true, 320, 180));
        assertNull(AimProjection.place(0, Double.NaN, true, 300, 200));
        assertNull(AimProjection.place(0, 0, false, 20, 20));
    }
}
