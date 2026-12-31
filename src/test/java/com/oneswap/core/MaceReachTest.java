package com.oneswap.core;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MaceReachTest {
    private static final Box BODY = new Box(-0.5, 0, -0.5, 0.5, 2, 0.5);

    static List<Vec3d> fall(Vec3d eye, Vec3d velocity, PlayerPath.Motion motion, int ticks, TargetTrack.Collision collision) {
        var start = new PlayerPath.Frame(Box.of(eye, 1, 2, 1), eye, velocity, velocity, false, true);
        return new PlayerPath(start, motion, (box, v) -> collision.adjust(v, box.getCenter().subtract(eye))).descent(1, ticks);
    }

    private static MaceReach descent(double height, double drop) {
        var eyes = fall(new Vec3d(0, height, 0), new Vec3d(0, -1, 0), (v, tick) -> v, 14,
                (v, offset) -> v);
        return new MaceReach(eyes, 3, drop);
    }

    @Test
    void shallowGlideCapsFallBeforeMovingAndThrustCarriesOverIntoTheReleaseVelocity() {
        assertEquals(1, DiveForecast.limitedFall(10, -0.4999));
        assertEquals(10, DiveForecast.limitedFall(10, -0.5));
        assertEquals(0.3, DiveForecast.limitedFall(0.3, -0.1));
        var v = new Vec3d(0, -0.4, 0);
        var first = new PlayerPath.Frame(Box.of(Vec3d.ZERO, 1, 1, 1), Vec3d.ZERO, v, v, false, true);
        var path = new PlayerPath(first, PlayerPath.glide(x -> x, new Vec3d(0, -1, 0), 1), (b, x) -> x);
        var release = path.at(1);
        assertEquals(-0.4, release.carry().y, 1e-9);
        assertEquals(-1.05, release.velocity().y, 1e-9);
        assertEquals(-1.05, path.at(2).carry().y, 1e-9);
    }

    @Test
    void cylinderUsesNearestHorizontalEdgeAndRelativeMotion() {
        var reach = descent(10, -1);
        assertTrue(reach.inCylinder(BODY.offset(3.5, -40, 0), Vec3d.ZERO));
        assertFalse(reach.inCylinder(BODY.offset(3, 0, 3), Vec3d.ZERO));
        assertTrue(reach.inCylinder(BODY.offset(6, 0, 0), new Vec3d(-0.5, 0, 0)));
        assertFalse(reach.inCylinder(BODY.offset(6, 0, 0), new Vec3d(0.5, 0, 0)));
        assertNull(reach.window(BODY, t -> new Vec3d(1, 0, 0).multiply(t), (a, b) -> true));
        var sideways = new MaceReach(List.of(new Vec3d(7, 6, 0), new Vec3d(3, 3, 0)), 3, -1);
        assertTrue(sideways.inCylinder(BODY, Vec3d.ZERO));
        assertNotNull(sideways.window(BODY, t -> Vec3d.ZERO, (a, b) -> true));
    }

    @Test
    void refinesEntryAndExitOnMovingBoxBetweenTicks() {
        var reach = descent(8.5, -1);
        var window = reach.window(BODY, t -> Vec3d.ZERO, (a, b) -> true);
        assertEquals(3.5, window.enter(), 0.001);
        assertEquals(11.5, window.exit(), 0.001);
        var edge = reach.window(BODY.offset(2.5, 0, 0), t -> Vec3d.ZERO, (a, b) -> true);
        assertEquals(6.5 - Math.sqrt(5), edge.enter(), 0.001);
        var moving = reach.window(BODY, t -> new Vec3d(0, 0.25, 0).multiply(t), (a, b) -> true);
        assertEquals(3.5 / 1.25, moving.enter(), 0.001);
        assertEquals(11.5 / 1.25, moving.exit(), 0.001);
    }

    @Test
    void fallingThresholdIsStrictAndLandingRemovesFutureAttacks() {
        assertTrue(descent(4, 0).window(BODY, t -> Vec3d.ZERO, (a, b) -> true).enter() > 0);
        assertEquals(0, descent(4, -0.01).window(BODY, t -> Vec3d.ZERO, (a, b) -> true).enter());
        assertEquals(1.5, descent(4, 1.5).window(BODY, t -> Vec3d.ZERO, (a, b) -> true).enter(), 0.001);
        var eyes = fall(new Vec3d(0, 7, 0), new Vec3d(0, -1, 0), PlayerPath.falling(0.08, Vec3d.ZERO), 14,
                (v, offset) -> offset.y < 0 ? Vec3d.ZERO : v);
        assertEquals(2, eyes.size());
        assertNull(new MaceReach(eyes, 3, -1).window(BODY, t -> Vec3d.ZERO, (a, b) -> true));
        assertNull(new MaceReach(List.of(new Vec3d(0, 6, 0), new Vec3d(0, -4, 0)), 3, -1)
                .window(BODY, t -> Vec3d.ZERO, (a, b) -> true));
    }

    @Test
    void justTouchingTheVanillaInteractionRadiusCannotAuthorizeAnAttack() {
        var onBoundary = new MaceReach(List.of(new Vec3d(3.5, 1, 0)), 3, -1);
        assertNull(onBoundary.window(BODY, t -> Vec3d.ZERO, (a, b) -> fail()));
        var inside = new MaceReach(List.of(new Vec3d(3.49999, 1, 0)), 3, -1);
        assertEquals(0, inside.window(BODY, t -> Vec3d.ZERO, (a, b) -> true).enter());
    }

    @Test
    void occlusionDelaysTheOpeningAndAnUnreachableBoxNeverCastsRays() {
        var reach = descent(8, -1);
        var later = reach.window(BODY, t -> Vec3d.ZERO, (eye, center) -> eye.y <= 4);
        assertEquals(4, later.enter());
        assertNull(reach.window(BODY, t -> Vec3d.ZERO, (eye, center) -> eye.y > 4));
        var single = reach.window(BODY, t -> Vec3d.ZERO, (eye, center) -> eye.y >= 4);
        assertTrue(single.enter() > 3 && single.enter() < 3.001);
        assertEquals(4, single.exit());
        assertNull(reach.window(BODY.offset(10, 0, 0), t -> Vec3d.ZERO, (a, b) -> fail()));
    }

    @Test
    void rocketThrustFollowsTheFirstGlideStepAndExpires() {
        var glide = PlayerPath.glide(v -> v.add(0, -0.1, 0), new Vec3d(0, -1, 0), 1);
        var path = fall(new Vec3d(0, 80, 0), new Vec3d(0, -0.9, 0), glide, 60, (v, off) -> v);
        assertEquals(79, path.get(1).y, 1e-8);
        assertEquals(77.55, path.get(2).y, 1e-8);
        assertEquals(76, path.get(3).y, 1e-8);
        var window = new MaceReach(path, 3, 1.5).window(BODY, t -> Vec3d.ZERO, (eye, center) -> true);
        assertNotNull(window);
        assertTrue(window.enter() > 14);
        assertEquals(1, fall(Vec3d.ZERO, Vec3d.ZERO, (v, tick) -> v.add(0, 1, 0),
                80, (v, off) -> fail()).size());
    }

    @Test
    void highSpeedDiveAndFreeFallShareTheSameReachBoundary() {
        var motion = PlayerPath.glide(v -> v, new Vec3d(0, -1, 0), 40);
        var start = new Vec3d(0, 90, 0);
        var path = fall(start, new Vec3d(0, -1.7, 0), motion, 80, (v, off) -> v);
        var window = new MaceReach(path, 3, 1.5).window(BODY, t -> Vec3d.ZERO, (a, b) -> true);
        assertEquals(50, window.enter(), 0.001);
        var drop = fall(start, Vec3d.ZERO.add(0, -0.08, 0), PlayerPath.falling(0.08, Vec3d.ZERO),
                80, (v, off) -> v);
        var free = new MaceReach(drop, 3, 1.5).window(BODY, t -> Vec3d.ZERO, (a, b) -> true);
        assertTrue(free.enter() > 14);
        assertTrue(drop.get((int) Math.ceil(free.enter())).y <= 5);
    }
}
