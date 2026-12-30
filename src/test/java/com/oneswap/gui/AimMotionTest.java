package com.oneswap.gui;

import com.oneswap.core.AimGuide.Area;
import com.oneswap.core.AimGuide.Kind;
import com.oneswap.core.AimGuide.Marker;
import com.oneswap.core.AimGuide.Snapshot;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AimMotionTest {
    private static Snapshot point(Kind kind, long source, double radians, boolean snap) {
        var direction = new Vec3d(Math.sin(radians), 0, Math.cos(radians));
        return new Snapshot(new Marker(kind, direction, 3), null, null, null, source, snap);
    }

    private static Snapshot intercept(double x, int id) {
        var area = new Area(Box.of(new Vec3d(x, 68, 10), 0.6, 1.8, 0.6), 4, 0.8);
        return new Snapshot(new Marker(Kind.PEARL, new Vec3d(0, 0, 1), 0), area, null, null, id, false);
    }

    @Test
    void bowOverlaysFadeFromFirstValidSolutionToFullDraw() {
        for (double first : new double[] {0.1, 0.4, 0.85, 0.96}) {
            assertEquals(0.2f, AimMotion.drawOpacity(first, first));
            float last = 0;
            for (int i = 0; i <= 100; i++) {
                double charge = first + (1 - first) * i / 100.0;
                float opacity = AimMotion.drawOpacity(first, charge);
                assertTrue(opacity > last && opacity <= 1);
                last = opacity;
            }
            assertEquals(1, last);
        }
        assertEquals(1, AimMotion.drawOpacity(1, 1));
        var nonBow = new AimMotion().sample(point(Kind.PEARL, 1, 0, false), null, 0, 50, 0);
        assertEquals(0xC0101520, nonBow.overlayTint(0xC0101520));
    }

    @Test
    void heatTransitionPreservesTotalOpacityUnderSourceOverBlending() {
        int[] prior = {0, 0x60FF8833, 0xFFFF4444, 0xFFFF4444};
        int[] next = {0xA0FF9933, 0xFFFF4444, 0xFFFF4444, 0};
        assertEquals(-1, HeatTextures.overlap(prior, prior));
        assertEquals(0, HeatTextures.overlap(new int[4], next));
        float overlap = HeatTextures.overlap(prior, next);
        for (float opacity : new float[] {0.25f, 0.75f, 1}) {
            for (int i = 0; i <= 20; i++) {
                float t = i / 20f;
                float weight = HeatTextures.previousOpacity(opacity, t, overlap);
                assertTrue(weight >= 0 && weight <= opacity);
                double expected = 0, result = 0;
                for (int j = 0; j < prior.length; j++) {
                    double a = (prior[j] >>> 24) / 255.0, b = (next[j] >>> 24) / 255.0;
                    expected += opacity * (a * (1 - t) + b * t);
                    double top = b * t * opacity;
                    result += top + (1 - top) * a * weight;
                }
                assertEquals(expected, result, 1e-6);
            }
        }
    }

    @Test
    void subpixelPositionsRemainDistinctAcrossSixFrames() {
        float last = 160;
        for (int i = 1; i <= 6; i++) {
            var position = AimProjection.place(i / 6.0, 0.25, false, 320, 180);
            assertEquals(160 + i / 6.0, position.x(), 0.00001);
            assertTrue(position.x() > last);
            assertEquals(90.25, position.y());
            last = position.x();
        }
    }

    @Test
    void zeroStrengthStillInterpolatesAndKeepsNodesRegistered() {
        var motion = new AimMotion();
        var a = point(Kind.PEARL, 8, 0, false);
        var b = point(Kind.PEARL, 8, 0.04, false);
        assertTrue(b.blendsFrom(a));
        motion.sample(a, null, 0, 50, 0);
        var mid = motion.sample(b, a, 0.5f, 0, 25_000_000);
        assertEquals(Math.sin(0.02), mid.marker().direction().x, 1e-9);
        assertEquals(Vec3d.ZERO, mid.shift());
        var smooth = motion.sample(b, a, 0.8f, 70, 40_000_000);
        Vec3d node = smooth.direction(a.marker().direction(), b.marker().direction()).normalize();
        assertTrue(node.distanceTo(smooth.marker().direction()) < 1e-6);
        assertTrue(smooth.shift().length() > 0);
        var disabled = motion.sample(b, a, 1, 0, 50_000_000);
        assertEquals(Vec3d.ZERO, disabled.shift());
    }

    @Test
    void compareJitterAndLagAtCommonRefreshRates() {
        for (int fps : new int[] {60, 120, 144, 240}) {
            double raw = 0, smooth = 0, maxError = 0;
            var jitter = new AimMotion();
            var track = new AimMotion();
            Snapshot oldJ = null, oldT = null, nowJ = null, nowT = null;
            int tick = -1;
            for (int frame = 0; frame < fps * 3; frame++) {
                double seconds = frame / (double) fps;
                long nanos = Math.round(seconds * 1e9);
                int next = frame * 20 / fps;
                if (tick != next) {
                    tick = next;
                    oldJ = nowJ;
                    oldT = nowT;
                    nowJ = point(Kind.PEARL, 4, (tick % 2 == 0 ? 1 : -1) * 0.001, false);
                    nowT = point(Kind.PEARL, 4, tick * 0.04, false);
                }
                float t = (float) (seconds * 20 - tick);
                var still = jitter.sample(nowJ, oldJ, t, 50, nanos);
                var fast = track.sample(nowT, oldT, t, 50, nanos);
                if (frame >= fps) {
                    double x = oldJ.marker().direction().lerp(nowJ.marker().direction(), t).normalize().x;
                    raw += x * x;
                    smooth += Math.pow(still.marker().direction().x, 2);
                    maxError = Math.max(maxError, fast.shift().length());
                    assertEquals(1, fast.marker().direction().length(), 1e-8);
                }
            }
            double ratio = Math.sqrt(smooth / raw);
            System.out.printf("%d FPS | RMS ratio %.4f | max added offset %.4f deg%n",
                    fps, ratio, Math.toDegrees(maxError));
            assertTrue(ratio < 0.7);
            assertTrue(maxError < 0.00301);
        }
    }

    @Test
    void instantTransitionsDoNotDragOldDirectionsThroughTheScene() {
        var motion = new AimMotion();
        var original = point(Kind.PEARL, 77, 0, false);
        var changed = point(Kind.PEARL, 22, 0.002, false);
        var turn = point(Kind.PEARL, 77, -0.005, true);
        var far = point(Kind.PEARL, 77, 0.5, false);
        for (var next : new Snapshot[]{changed, turn, far, point(Kind.CHARGE, 77, 0.04, true)}) {
            assertFalse(next.blendsFrom(original));
            motion.sample(original, null, 1, 100, 0);
            var frame = motion.sample(next, null, 0, 100, 10_000_000);
            assertEquals(next.marker(), frame.marker());
            assertEquals(Vec3d.ZERO, frame.shift());
        }
        assertNull(motion.sample(null, null, 0, 80, 20_000_000));
    }

    @Test
    void rescueAndInterceptHaveAStrictBudgetIncludingInterpolation() {
        for (var kind : new Kind[] {Kind.COUNTDOWN, Kind.WATER, Kind.SNOW, Kind.WIND}) {
            var motion = new AimMotion();
            var old = point(kind, 4, 0, false);
            var current = point(kind, 4, 0.09, false);
            motion.sample(old, null, 1, 100, 0);
            assertTrue(current.blendsFrom(old));
            assertFalse(current.blendsFrom(point(kind, 5, 0, false)));
            for (int i = 0; i <= 10; i++) {
                var frame = motion.sample(current, old, i / 10f, 100, (i + 1) * 5_000_000L);
                assertTrue(frame.marker().direction().distanceTo(current.marker().direction()) < 0.00201);
            }
        }
    }

    @Test
    void interceptUsesWorldUnitsAndRetainsBoxDimensions() {
        var motion = new AimMotion();
        var from = intercept(3000000, 6);
        var to = intercept(3000000.2, 6);
        assertTrue(to.blendsFrom(from));
        assertFalse(to.blendsFrom(intercept(3000000, 5)));
        assertFalse(to.blendsFrom(intercept(3000010, 6)));
        motion.sample(from, null, 0, 50, 0);
        var mid = motion.sample(to, from, 0.5f, 50, 25_000_000L);
        assertEquals(3000000.1, mid.area().bounds().getCenter().x, 0.025001);
        assertEquals(0.6, mid.area().bounds().getLengthX(), 1e-8);
        assertEquals(1.8, mid.area().bounds().getLengthY(), 1e-8);
        assertEquals(to.area().ticks(), mid.area().ticks());
    }

    @Test
    void badFrameTimingResetsFilterWithoutOvershoot() {
        var filter = new OneEuroFilter();
        filter.reset(Vec3d.ZERO);
        var pos = new Vec3d(0.001, 0.001, 0);
        var smooth = filter.apply(pos, 0.01, 0.5, 42, 0.003);
        assertTrue(smooth.x > 0 && smooth.x < pos.x);
        assertEquals(smooth.x, smooth.y);
        assertEquals(pos, filter.apply(pos, 0.5, 0.5, 42, 0.003));
        assertEquals(Vec3d.ZERO, filter.apply(Vec3d.ZERO, 0, 0.5, 42, 0.003));
    }
}
