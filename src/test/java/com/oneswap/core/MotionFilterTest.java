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
        var filter = new MotionFilter();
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
        var filter = new MotionFilter();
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
        var filter = new MotionFilter();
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
        var filter = new MotionFilter();
        for (int i = 0; i <= 45; i++) {
            var s = update(filter, i, (i / 3) * 0.6);
            if (i > 15) {
                assertEquals(0.2, s.velocity().x, 0.005);
                assertEquals(0.2 * i, s.position().x, 0.01);
            }
        }
    }

    @Test
    void jumpingPlayerLandsAndStopsAtWall() {
        Vec3d start = new Vec3d(0, 0.42, 0);
        var points = TargetTrack.predict(start, new Vec3d(0.25, 0.42, 0), 0.08, (v, offset) ->
                new Vec3d(Math.min(v.x, 1.1 - offset.x), Math.max(v.y, -start.y - offset.y), 0));
        assertEquals(0.7532, points[1].y, 1e-7);
        assertTrue(points[4].y > 1.2);
        assertEquals(0, points[13].y, 1e-7);
        assertEquals(1.1, points[60].x, 1e-7);
        assertEquals(0, points[60].y, 1e-7);
    }
}
