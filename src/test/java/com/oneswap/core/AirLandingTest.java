package com.oneswap.core;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AirLandingTest {
    private static final Vec3d FORWARD = new Vec3d(0, 0, 1);

    private static PlayerPath descending(double x, double y, double dx) {
        var feet = new Vec3d(x, y, 0);
        var body = Box.of(feet.add(0, 0.9, 0), 0.6, 1.8, 0.6);
        var speed = new Vec3d(dx, -1, 0);
        var first = new PlayerPath.Frame(body, feet.add(0, 1.62, 0), speed, speed, false, true);
        return new PlayerPath(first, (v, t) -> v, (box, v) -> new Vec3d(v.x, Math.max(-box.minY, v.y), v.z));
    }

    @Test
    void onlyGlidingBypassesTheStrictAccumulatedFallDistanceThreshold() {
        for (double distance : new double[]{0, 1.25, Math.nextDown(1.5), 1.5}) {
            assertFalse(AirLanding.eligible(false, distance));
            assertTrue(AirLanding.eligible(true, distance));
        }
        assertTrue(AirLanding.eligible(false, Math.nextUp(1.5)));
        assertTrue(AirLanding.eligible(false, 10));
    }

    @Test
    void bothPosesBlendOnlyAcrossContinuousGroundAndAdjacentMotion() {
        for (boolean gliding : new boolean[]{true, false}) {
            var path = descending(0, 6, 0.15);
            var before = AirLanding.project(path, gliding, FORWARD, null, p -> true, p -> true);
            var current = descending(0.15, 5, 0.25);
            var next = AirLanding.project(current, gliding, FORWARD, before, p -> true, p -> true);
            assertEquals(0.6, next.width(), 1e-8);
            assertEquals(0.025, next.feet().y, 1e-8);
            assertEquals(before.feet(), next.center(0));
            assertTrue(next.feet().distanceTo(before.feet()) > 0.5);
            for (int frames : new int[]{2, 3, 7, 12}) {
                for (int i = 0; i <= frames; i++) {
                    assertEquals(0, before.feet().lerp(next.feet(), (double) i / frames)
                            .distanceTo(next.center((float) i / frames)), 1e-6);
                }
            }
            var gap = AirLanding.project(current, gliding, FORWARD, before, p -> true, p -> p.x < 1.45);
            assertEquals(gap.feet(), gap.center(0));
            assertNull(AirLanding.project(current, gliding, FORWARD, before, p -> false, p -> true));
        }
    }

    @Test
    void foldingAndActualVelocityChangesImmediatelyReplaceTheOldLanding() {
        var prior = AirLanding.project(descending(0, 6, 0.1), true, FORWARD, null, p -> true, p -> true);
        for (var current : new AirLanding[]{
                AirLanding.project(descending(0.1, 5, 0.15), false, FORWARD, prior, p -> true, p -> true),
                AirLanding.project(descending(0.1, 5, 0.4), true, FORWARD, prior, p -> true, p -> true),
                AirLanding.project(descending(0.1, 5, 0.15), true, FORWARD.negate(), prior, p -> true, p -> true),
                AirLanding.project(descending(1.1, 5, 0.15), true, FORWARD, prior, p -> true, p -> true)}) {
            assertNotEquals(prior.feet(), current.feet());
            assertEquals(current.feet(), current.center(0));
        }
    }

    @Test
    void predictionsUseObservedSpeedAndCurrentSteeringWithoutASecondImpulse() {
        Vec3d feet = new Vec3d(0, 6, 0);
        var body = Box.of(feet.add(0, 0.9, 0), 0.6, 1.8, 0.6);
        var speed = new Vec3d(0.2, -0.4, 0.9);
        var first = new PlayerPath.Frame(body, feet.add(0, 1.62, 0), speed, speed, false, true);
        var steering = PlayerPath.airControl(1, 0, 90, false);
        assertEquals(0, steering.distanceTo(new Vec3d(0, 0, 0.02)), 1e-6);
        assertEquals(0.026, PlayerPath.airControl(1, 1, 0, true).length(), 1e-6);
        var path = new PlayerPath(first, PlayerPath.falling(0.08, steering), (box, v) ->
                new Vec3d(v.x, Math.max(-box.minY, v.y), Math.min(2 - box.maxZ, v.z)));
        var landing = AirLanding.project(path, false, FORWARD, null, p -> true, p -> true);
        assertEquals(0.92, path.at(1).feet().z, 1e-6);
        assertEquals(1.7, landing.feet().z, 1e-6);
        assertSame(first, path.at(0));
    }
}
