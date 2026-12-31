package com.oneswap.core;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.*;

class PredictionReplayTest {
    @org.junit.jupiter.api.BeforeAll
    static void registries() {
        net.minecraft.SharedConstants.createGameVersion();
        net.minecraft.Bootstrap.initialize();
    }

    private static final int[] HORIZONS = {2, 5, 10, 20};
    private static final Vec3d ORIGIN = new Vec3d(0, 1.52, 0);

    private static Vec3d phantom(int t) {
        int phase = Math.min(t, 36);
        return new Vec3d(6 * Math.sin(phase * 0.065), 18, 32 + 6 * Math.cos(phase * 0.065))
                .add(new Vec3d(-0.34, -0.46, -0.67).multiply(t - phase));
    }

    private static Vec3d slime(int t) {
        double y = 0, v = 0.42;
        for (int k = 0; k < t % 22; k++) {
            y = Math.max(0, y + v);
            v = (v - 0.08) * 0.98;
        }
        return new Vec3d(0.08 * t, y, 20);
    }

    @Test
    void replayTargets() {
        replay("ground", t -> new Vec3d(0.21 * t, 0, 27), false);
        replay("phantom", PredictionReplayTest::phantom, true);
        replay("slime", PredictionReplayTest::slime, false);
    }

    private void replay(String name, IntFunction<Vec3d> truth, boolean flying) {
        var filter = new MotionFilter(1);
        double[] errors = new double[4];
        int valid = 0;
        double angle = 0;
        var arrow = new ArrowBallistics(ORIGIN, Vec3d.ZERO, 3);
        for (int tick = 1; tick <= 48; tick++) {
            Vec3d p = truth.apply(tick);
            double gravity = !flying && p.y > 0 ? 0.08 : 0;
            var m = flying ? filter.flight(tick, p, p.subtract(truth.apply(tick - 1)))
                    : filter.observe(tick, p, p.subtract(truth.apply(tick - 1)), p.y == 0, gravity);
            var path = TargetTrack.predict(m.position(), m.velocity(), gravity, filter.turn(), null,
                    (v, off) -> new Vec3d(v.x, Math.max(v.y, -off.y - p.y), v.z));
            if (tick <= 8) continue;
            for (int i = 0; i < HORIZONS.length; i++) {
                int t = HORIZONS[i];
                errors[i] += path.apply(t).distanceTo(truth.apply(tick + t)) / 40;
            }
            int now = tick;
            var expected = arrow.solve(t -> truth.apply(now + t).add(0, 0.5, 0));
            var hit = arrow.solve(t -> path.apply(t).add(0, 0.5, 0));
            if (hit != null && expected != null) {
                valid++;
                angle += Math.toDegrees(Math.acos(Math.clamp(expected.direction().dotProduct(hit.direction()), -1, 1)));
            }
        }
        System.out.printf("%s MAE %.4f %.4f %.4f %.4f angle %.4f valid %d/40%n",
                name, errors[0], errors[1], errors[2], errors[3], angle / valid, valid);
        assertEquals(40, valid);
        if (flying) {
            assertTrue(errors[2] < 1);
            assertTrue(angle / valid < 1);
        }
    }

    @Test
    void jumpSampleSurvivesCeilingAndLandingWithoutStartingAnotherJump() {
        var filter = new MotionFilter(1);
        filter.observe(0, Vec3d.ZERO, Vec3d.ZERO, true, 0);
        Vec3d pulse = new Vec3d(0, 0.42, 0);
        var jump = filter.observe(1, pulse, pulse, false, 0.08);
        assertTrue(jump.snap());
        var path = TargetTrack.predict(jump.position(), jump.velocity(), 0.08, 0, null,
                (v, p) -> new Vec3d(0, Math.clamp(v.y, -p.y - 0.42, 0.18 - p.y), 0));
        assertEquals(0.60, path.apply(1).y, 1e-8);
        assertEquals(0, path.apply(10).y, 1e-8);
        assertEquals(0, path.apply(60).y, 1e-8);
        assertEquals(0, filter.observe(2, Vec3d.ZERO, pulse.negate(), true, 0).velocity().y, 1e-10);
        assertTrue(filter.observe(3, pulse, pulse, false, 0.08).snap());
    }

    @Test
    void delayedGlidingShotAgreesWithIndependentRelease() {
        Vec3d v = new Vec3d(0.1, -0.6, 0.8);
        var path = new PlayerPath(new PlayerPath.Frame(Box.of(ORIGIN, 0.6, 0.6, 0.6), ORIGIN, v, v, false, true),
                PlayerPath.glide(step -> step.multiply(0.99, 0.98, 0.99), new Vec3d(0, 0, 1), 4), (box, step) -> step);
        var shot = new RangedShot(RangedShot.Weapon.BOW, 14, 0, ORIGIN.add(0, -0.1, 0), v);
        Vec3d[] feet = new Vec3d[91];
        Arrays.setAll(feet, t -> new Vec3d(0.14 * t, 0, 26));
        var target = new TargetTrack.Forecast(null, t -> feet[t], 0.6, 1.8, false);
        Vec3d eye = ORIGIN;
        for (int tick = 1; tick <= 10; tick++) {
            if (tick > 1 && tick <= 5) v = v.multiply(0.5).add(0, 0, 0.85);
            v = v.multiply(0.99, 0.98, 0.99);
            eye = eye.add(v);
            int w = tick;
            var actual = ArrowAim.delayed(shot.after(w, path.at(w)), target, w,
                    ArrowBallisticsTest.scene(target, (a, b) -> true), ArrowBallisticsTest.TARGET);
            var fresh = new RangedShot(shot.weapon(), 14 + w, 0, eye.add(0, -0.1, 0), v);
            var expected = fresh.projectile().solve(t -> new Vec3d((w + t) * 0.14, 0.9, 26));
            assertNotNull(actual);
            assertEquals(0, actual.direction().distanceTo(expected.direction()), 1e-8);
        }
    }

    @Test
    void boostedShooter() {
        Vec3d initial = new Vec3d(0, -0.4, 0.6);
        Vec3d expected = ORIGIN;
        Vec3d velocity = initial;
        var path = new PlayerPath(new PlayerPath.Frame(Box.of(ORIGIN, 0.6, 0.6, 0.6), ORIGIN, initial, initial, false, true),
                PlayerPath.glide(v -> v.multiply(0.99, 0.98, 0.99).add(0, -0.03, 0), new Vec3d(0, 0, 1), 6),
                (box, v) -> v);
        for (int t = 1; t <= 20; t++) {
            if (t >= 2 && t <= 7) velocity = velocity.multiply(0.5).add(0, 0, 0.85);
            velocity = velocity.multiply(0.99, 0.98, 0.99).add(0, -0.03, 0);
            expected = expected.add(velocity);
            Vec3d actual = path.at(t).eye();
            assertEquals(0, actual.distanceTo(expected), 1e-8);
            if (t == 2 || t == 5 || t == 10 || t == 20) {
                System.out.printf("glide %d %.4f%n", t, actual.distanceTo(expected));
            }
        }
    }

    @Test
    void densePaths() {
        long[] times = new long[400];
        var testBox = Box.of(new Vec3d(0, 1, 30), 0.6, 1.8, 0.6);
        for (int i = -200; i < times.length; i++) {
            long start = System.nanoTime();
            int queries = 0, hits = 0;
            for (int k = 0; k < 8; k++) {
                var arrow = new ArrowBallistics(ORIGIN, Vec3d.ZERO, 3);
                var dest = testBox.getCenter().add(k * 0.1, 0, 0);
                var solution = arrow.solve(t -> dest);
                Vec3d v = solution.direction().multiply(3), from = ORIGIN;
                for (int t = 0; t < solution.ticks(); t++) {
                    Vec3d to = from.add(v);
                    for (int j = 0; j < 16; j++) {
                        if (ProjectilePath.nearer(null, from, to, t, null,
                                testBox.offset(j * 0.4, 0, j - 4), Vec3d.ZERO) != null) hits++;
                        queries++;
                    }
                    from = to;
                    v = ArrowBallistics.nextVelocity(v);
                }
            }
            if (i >= 0) times[i] = System.nanoTime() - start;
            if (i == 0) System.out.printf("8 solves %d queries %d hits%n", queries, hits);
        }
        Arrays.sort(times);
        System.out.printf("logic ns %d %d%n", times[200], times[379]);
    }
}
