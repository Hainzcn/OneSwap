package com.oneswap.core;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class MotionFilterTest {
    private static Vec3d at(double x) {
        return new Vec3d(x, 64, -20);
    }

    private static MotionFilter.Estimate update(MotionFilter filter, int tick, double x) {
        return filter.observe(tick, at(x), Vec3d.ZERO, true, 0);
    }

    @Test
    void noisyConstantSpeedImprovesOverSingleDeltaAndTracksCovariance() {
        var filter = new MotionFilter(1);
        var random = new Random(2431);
        double last = 0, raw = 0, adaptive = 0, fixed = 0;
        double x = 0, v = 0;
        for (int i = 0; i < 210; i++) {
            double sample = i * 0.23 + random.nextGaussian() * 0.015;
            var state = update(filter, i, sample);
            // 稳态常增益位置、速度滤波作为平滑基线。
            double error = sample - (x + v);
            x += v + 0.39 * error;
            v += 0.094 * error;
            if (i >= 10) {
                double truth = (i + 20) * 0.23;
                raw += Math.abs(sample + (sample - last) * 20 - truth);
                fixed += Math.abs(x + 20 * v - truth);
                adaptive += Math.abs(state.position().x + state.velocity().x * 20 - truth);
                assertTrue(state.variance(20) > state.variance(1));
                assertTrue(state.xx() * state.vv() >= state.xv() * state.xv() - 1e-12);
            }
            last = sample;
        }
        System.out.printf("20 tick MAE, delta %.4f fixed %.4f adaptive %.4f%n", raw / 200, fixed / 200, adaptive / 200);
        assertTrue(adaptive < raw / 3);
        assertTrue(adaptive / 200 < 0.1);
    }

    @Test
    void reversalsStopsKnockbackAndTeleportDiscardOldVelocity() {
        var filter = new MotionFilter(1);
        for (int i = 0; i <= 15; i++) {
            update(filter, i, i * 0.2);
        }
        var reversed = update(filter, 16, 2.8);
        assertTrue(reversed.snap());
        assertEquals(-0.2, reversed.velocity().x, 1e-7);
        assertTrue(reversed.maneuver() > 0.5);
        assertTrue(reversed.withDelay(2).variance(20) > reversed.variance(20));
        assertEquals(reversed.position(), reversed.withDelay(2).position());
        update(filter, 17, 2.8);
        assertEquals(0, update(filter, 18, 2.8).velocity().x, 1e-7);
        assertEquals(0.85, update(filter, 19, 3.65).velocity().x, 1e-7);
        var warp = update(filter, 20, 25);
        assertEquals(at(25), warp.position());
        assertEquals(Vec3d.ZERO, warp.velocity());
    }

    @Test
    void repeatedInterpolationDestinationDoesNotCountAsFreshPosition() {
        var filter = new MotionFilter(2);
        MotionFilter.Estimate state = null;
        for (int i = 0; i <= 40; i++) {
            state = update(filter, i, (i / 2) * 0.4);
        }
        assertEquals(0.2, state.velocity().x, 0.005);
        var missing = update(filter, 41, 8);
        assertEquals(8.2, missing.position().x, 0.01);
        assertTrue(missing.variance(10) > state.variance(10));
        assertTrue(update(filter, 48, 9).snap());
    }

    @Test
    void threeTickUpdatesDoNotCreateAlternatingStopsAndKnockback() {
        var filter = new MotionFilter(3);
        for (int i = 0; i <= 45; i++) {
            var s = update(filter, i, (i / 3) * 0.6);
            if (i > 15) {
                assertEquals(0.2, s.velocity().x, 0.005);
                assertEquals(0.2 * i, s.position().x, 0.01);
            }
        }
    }

    @Test
    void slowTargetsKeepTheirLeadAcrossAllThreeInterpolationPhases() {
        for (double speed : new double[]{0.025, 0.04, 0.05, 0.06, 0.07, 0.18}) {
            for (int phase = 0; phase < 3; phase++) {
                checkLead(speed, phase, 3);
            }
        }
    }

    @Test
    void jitterInArrivalTimesDoesNotImplyChangesInSpeed() {
        for (double speed : new double[]{0.06, 0.18}) {
            checkLead(speed, 0, 2, 4);
            checkLead(speed, 0, 2, 4, 4, 2, 3, 2, 3, 4);
            checkLead(speed, 0, 2, 5, 1, 4, 3);
            checkLead(speed, 0, 5, 1, 4, 3, 2);
            checkLead(speed, 0, 4, 4, 2, 3, 2, 3, 4, 2);
            checkLead(speed, 0, 3, 4, 2, 3, 3, 3);
            checkLead(speed, 0, 3, 2, 3, 4, 3, 3);
        }
    }

    private static void checkLead(double speed, int phase, int... intervals) {
        var filter = new MotionFilter(3);
        var arrow = new ArrowBallistics(new Vec3d(0, 1.52, 0), Vec3d.ZERO, 3);
        int next = 3 - phase;
        int packets = 0;
        double visible = -6 - speed * (3 - phase);
        int remaining = 3 - phase;
        double endpoint = -6;
        double previous = Double.NaN;
        for (int tick = 0; tick < 90; tick++) {
            if (tick == next) {
                packets++;
                endpoint = Math.rint((-6 + packets * 3 * speed) * 4096) / 4096;
                next += intervals[(packets - 1) % intervals.length];
                remaining = 3;
            }
            double dx = remaining == 0 ? 0 : (endpoint - visible) / remaining--;
            visible += dx;
            var state = filter.observe(tick, new Vec3d(endpoint, 0, 30), new Vec3d(dx, 0, 0), true, 0);
            if (tick < 24) continue;
            String context = "tick=" + tick + ", speed=" + speed + ", phase=" + phase;
            assertFalse(state.snap(), context);
            assertEquals(speed, state.velocity().x, 0.001, context);
            if (intervals.length == 1) assertEquals(-6 + speed * (tick + phase), state.position().x, 0.001, context);
            var path = TargetTrack.predict(state.position(), state.velocity(), 0, 0, null, (v, offset) -> v);
            var target = new TargetTrack.Forecast(state, path, 0.6, 1.8, false);
            var hit = arrow.solve(target::center);
            var trail = ArrowAim.movement(target, hit.ticks(), p -> true);
            var impact = trail.getLast();
            var secondary = SecondaryAim.predict(arrow, target.center(0), state.velocity());
            assertEquals(impact.x, secondary.point().x, 1e-6, context);
            assertEquals(speed * hit.ticks(), impact.x - trail.getFirst().x, 0.015, context);
            if (Double.isFinite(previous)) assertEquals(speed, impact.x - previous, 0.025, context);
            previous = impact.x;
        }
    }

    @Test
    void alternatingIntervalsConvergeEvenWithoutAnInitialVelocity() {
        var filter = new MotionFilter(3);
        int packets = 0;
        for (int tick = 0; tick < 90; tick++) {
            if (tick % 6 == 2 || tick % 6 == 0) packets++;
            var state = update(filter, tick, packets * 0.54);
            if (tick < 24) continue;
            assertEquals(0.18, state.velocity().x, 0.001);
            assertFalse(state.snap());
        }
    }

    @Test
    void missingSlowSamplesExpireAndReversalRemainsImmediate() {
        var filter = new MotionFilter(3);
        for (int tick = 0; tick <= 30; tick++) update(filter, tick, (tick / 3) * 0.18);
        assertEquals(0.06, update(filter, 31, 1.8).velocity().x, 0.001);
        assertEquals(0.06, update(filter, 32, 1.8).velocity().x, 0.001);
        var reverse = update(filter, 33, 1.62);
        assertTrue(reverse.snap());
        assertEquals(-0.06, reverse.velocity().x, 0.001);
        for (int tick = 34; tick <= 36; tick++) update(filter, tick, 1.62);
        var stop = update(filter, 37, 1.62);
        assertEquals(0, stop.velocity().x, 1e-8);
        assertEquals(1.62, stop.position().x, 1e-8);
        assertFalse(update(filter, 38, 1.62).snap());
    }

    @Test
    void startingAfterRestUsesTheObservedCadence() {
        for (int period = 1; period <= 3; period++) {
            var filter = new MotionFilter(period);
            for (int tick = 0; tick < 40; tick++) update(filter, tick, 0);
            for (int tick = 40; tick <= 65; tick++) {
                var state = update(filter, tick, (1 + (tick - 40) / period) * period * 0.06);
                assertEquals(0.06, state.velocity().x, 0.001);
                assertEquals((tick - 40 + period) * 0.06, state.position().x, 0.001);
            }
        }
    }

    @Test
    void repeatedNetworkEndpointAdvancesTheJumpAndLazyQueriesOnlyVisitNewSegments() {
        var filter = new MotionFilter(3);
        filter.observe(0, Vec3d.ZERO, Vec3d.ZERO, true, 0);
        var first = new Vec3d(0, 0.42, 0);
        filter.observe(1, first, first, false, 0.08);
        var repeated = filter.observe(2, first, Vec3d.ZERO, false, 0.08);
        assertEquals(0.7532, repeated.position().y, 1e-8);
        assertEquals(0.3332, repeated.velocity().y, 1e-8);
        int[] visits = {0};
        var path = TargetTrack.predict(first, first, 0.08, 0, null, (step, offset) -> {
            visits[0]++;
            return step;
        });
        assertEquals(0, visits[0]);
        assertEquals(repeated.position(), path.apply(1));
        path.apply(8);
        path.apply(3);
        assertEquals(8, visits[0]);
        path.apply(9);
        assertEquals(9, visits[0]);
    }

    @Test
    void jumpingPlayerLandsAndStopsAtWall() {
        Vec3d start = new Vec3d(0, 0.42, 0);
        var points = TargetTrack.predict(start, new Vec3d(0.25, 0.42, 0), 0.08, 0, null, (v, offset) ->
                new Vec3d(Math.min(v.x, 1.1 - offset.x), Math.max(v.y, -start.y - offset.y), 0));
        assertEquals(0.7532, points.apply(1).y, 1e-7);
        assertTrue(points.apply(4).y > 1.2);
        assertEquals(0, points.apply(13).y, 1e-7);
        assertEquals(1.1, points.apply(60).x, 1e-7);
        assertEquals(0, points.apply(60).y, 1e-7);
    }
}
