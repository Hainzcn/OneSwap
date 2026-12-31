package com.oneswap.core;

import com.oneswap.mixin.GameRendererAccessor;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class HudViewTest {
    @BeforeAll
    static void registries() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    @Test
    void centeredAndOffscreenThreatsKeepWorldAzimuthAsPitchChanges() {
        for (float pitch : new float[]{0, 0.8f, -1.57f}) {
            var view = new HudView(Vec3d.ZERO, new Quaternionf().rotationX(pitch), 1.2, 1.8);
            assertEquals(-Math.PI / 2, view.bearing(new Vec3d(0, -3, -6)), 1e-5);
            assertEquals(Math.PI / 2, view.bearing(new Vec3d(0, 20, 12)), 1e-5);
            assertEquals(0, view.bearing(new Vec3d(4, 0, 0)), 1e-5);
            assertEquals(Math.PI, Math.abs(view.bearing(new Vec3d(-4, 0, 0))), 1e-5);
        }
        var rotated = new HudView(Vec3d.ZERO, new Quaternionf().rotationY((float) Math.PI / 2), 1, 1);
        assertEquals(-Math.PI / 2, rotated.bearing(new Vec3d(-4, 2, 0)), 1e-5);
        assertEquals(0, rotated.bearing(new Vec3d(0, 2, -4)), 1e-5);
        assertEquals(-Math.PI / 2, rotated.bearing(new Vec3d(0, 3, 0)), 1e-5);
        assertEquals(Math.PI / 2, rotated.bearing(new Vec3d(0, -3, 0)), 1e-5);
    }

    @Test
    void rendererExposesDynamicFov() {
        assertTrue(GameRendererAccessor.class.isAssignableFrom(GameRenderer.class));
    }

    @Test
    void simulationDistanceUsesTheWorldSourceAndPreservesZero() {
        assertEquals(5, TargetScan.simulationDistance(true, 5, 12));
        assertEquals(3, TargetScan.simulationDistance(false, 8, 3));
        assertEquals(9, TargetScan.simulationDistance(false, 4, 9));
        assertEquals(0, TargetScan.simulationDistance(false, 4, 0));
        assertEquals(4, TargetScan.simulationDistance(false, 4, -1));
    }

    @Test
    void simulationRangeUsesWholeChunksEvenAcrossTheOrigin() {
        var player = new Vec3d(-0.1, 65, 16.1);
        var chunk = new ChunkPos(-1, 1);
        var bounds = TargetScan.searchBounds(player, chunk, 2);
        assertEquals(-48, bounds.minX);
        assertEquals(32, bounds.maxX);
        assertEquals(-16, bounds.minZ);
        assertEquals(64, bounds.maxZ);
        for (int x = -5; x < 5; x++) {
            for (int z = -5; z < 5; z++) {
                var candidate = new ChunkPos(x, z);
                boolean within = chunk.getChebyshevDistance(candidate) <= 2;
                assertEquals(within, bounds.contains(candidate.getStartX(), 65, candidate.getStartZ()));
                assertEquals(within, bounds.contains(candidate.getEndX() + .99, 65, candidate.getEndZ() + .99));
            }
        }
        var far = TargetScan.searchBounds(player, chunk, 12);
        assertEquals(192, far.getLengthX(), 1e-6);
        assertEquals(192, far.getLengthY(), 1e-6);
        assertEquals(192, far.getLengthZ(), 1e-6);
    }

    @Test
    void projectionMatchesPerspectiveMatrixAcrossFovAndCameraRotations() {
        for (int fov : new int[]{30, 70, 110}) {
            var q = new Quaternionf().rotationYXZ(1.31f, -0.6f, 0.08f);
            var matrix = new Matrix4f().perspective((float) Math.toRadians(fov), 16f / 9, 0.05f, 512);
            var view = new HudView(Vec3d.ZERO, q, matrix.m00(), matrix.m11());
            matrix.rotate(q.conjugate(new Quaternionf()));
            for (int i = -6; i <= 6; i++) {
                var direction = new Vector3f(i, i * 0.6f, -8).rotate(q);
                var p = view.project(new Vec3d(direction));
                var expected = matrix.transformProject(direction);
                assertFalse(p.behind());
                assertEquals(expected.x, p.x(), 1e-5);
                assertEquals(-expected.y, p.y(), 1e-5);
            }
        }
    }

    @Test
    void collectionKeepsBoundarySlackButRejectsDistantSidesAndRear() {
        var view = new HudView(new Vec3d(10, 5, 0), new Quaternionf(), 1, 2);
        var nearEdge = Box.of(new Vec3d(53, 5, -50), 0.6, 1.8, 0.6);
        assertTrue(view.intersects(nearEdge, 85));
        assertFalse(view.intersects(nearEdge, 60));
        assertTrue(view.intersects(nearEdge, 100));
        assertFalse(view.intersects(Box.of(new Vec3d(10, 34, -50), 1, 2, 1), 100));
        assertFalse(view.intersects(Box.of(new Vec3d(10, 5, 8), 1, 2, 1), 100));
        assertTrue(view.project(new Vec3d(0, 0, 1)).behind());
    }

    @Test
    void projectileCullingKeepsMovingBodiesAcrossTheFullFlight() {
        var ray = ProjectilePath.Corridor.of(Vec3d.ZERO, new Vec3d(1, 0, 1));
        var side = Box.of(new Vec3d(10, 0, 20), 1, 2, 1);
        assertFalse(ray.intersects(side, Vec3d.ZERO));
        assertTrue(ray.intersects(side, new Vec3d(0.5, 0, 0)));
        assertFalse(ray.intersects(Box.of(new Vec3d(80, 0, 80), 1, 2, 1), Vec3d.ZERO));
        var random = new Random(32988);
        for (int i = 0; i < 2000; i++) {
            var origin = new Vec3d(140.5, 60, -337.3);
            var velocity = i % 10 == 0 ? new Vec3d(0, 3, 0)
                    : new Vec3d(random.nextDouble(-3, 3), 0, random.nextDouble(-3, 3));
            var motion = new Vec3d(random.nextDouble(-1, 1), 0, random.nextDouble(-1, 1));
            double t = random.nextDouble(0, ArrowBallistics.MAX_TICKS);
            var crossing = origin.add(velocity.multiply(ArrowBallistics.reach(t, 1))).subtract(motion.multiply(t));
            var body = Box.of(crossing.add(0.29, 0, -0.29), 0.6, 1, 0.6);
            assertTrue(ProjectilePath.Corridor.of(origin, velocity).intersects(body, motion));
        }
    }
}
