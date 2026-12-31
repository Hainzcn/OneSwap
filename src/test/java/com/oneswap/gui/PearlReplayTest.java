package com.oneswap.gui;

import com.oneswap.core.AimGuide.Interception;
import java.util.UUID;
import com.oneswap.core.AimGuide.Kind;
import com.oneswap.core.AimGuide.Marker;
import com.oneswap.core.AimGuide.Snapshot;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class PearlReplayTest {
    @Test
    void countdownAndRelease() {
        for (int fps : new int[] {30, 60, 144}) {
            var motion = new AimMotion();
            Snapshot old = null, current = null;
            int tick = -1, resets = 0;
            double step = 0, jump = 0, lag = 0, last = 0, speed = 0;
            for (int frame = 0; frame < fps; frame++) {
                int k = frame * 20 / fps;
                if (k != tick) {
                    tick = k;
                    old = current;
                    boolean ready = k % 10 >= 8;
                    double a = (k % 10) * 0.009;
                    current = k == 10 ? null : new Snapshot(new Marker(ready ? Kind.CHARGE : Kind.COUNTDOWN,
                            new Vec3d(Math.sin(a), 0, Math.cos(a)),
                            new Interception(new UUID(1, k / 10), 22, Vec3d.ZERO, 0.015)), null, null, null, k / 10, false);
                    if (current != null && !current.blendsFrom(old)) {
                        old = null;
                        resets++;
                    }
                }
                var sample = motion.sample(current, old, frame * 20f / fps - k, 50, (long) frame * 1_000_000_000 / fps);
                if (current == null) {
                    assertNull(sample);
                    continue;
                }
                double direction = Math.asin(sample.marker().direction().x);
                double delta = k == 11 ? 0 : direction - last;
                jump = Math.max(jump, Math.abs(delta - speed) * fps);
                step = Math.max(step, Math.abs(delta));
                lag = Math.max(lag, Math.abs(direction - Math.asin(current.marker().direction().x)));
                last = direction;
                speed = delta;
            }
            assertEquals(2, resets);
            assertTrue(step < 0.008);
            assertTrue(lag < 0.015);
            System.out.printf("wind %d fps step %.5f jump %.5f lag %.5f resets %d%n", fps, step, jump, lag, resets);
        }
    }

    @Test
    void immediateReleaseStaysInsideToleranceAndRejectsOtherBranches() {
        var motion = new AimMotion();
        UUID id = new UUID(4, 5);
        var old = new Snapshot(new Marker(Kind.COUNTDOWN, new Vec3d(0, 0, 1),
                new Interception(id, 24, Vec3d.ZERO, 0.01)), null, null, null, 2, false);
        var next = new Snapshot(new Marker(Kind.CHARGE, new Vec3d(0.06, 0, 1).normalize(),
                new Interception(id, 24, Vec3d.ZERO, 0.003)), null, null, null, 2, false);
        assertTrue(next.blendsFrom(old));
        motion.sample(old, null, 0, 90, 1);
        var frame = motion.sample(next, old, 0, 90, 16_000_000);
        assertEquals(Kind.CHARGE, frame.marker().kind());
        assertTrue(frame.marker().direction().distanceTo(next.marker().direction()) < 0.003);
        for (var invalid : new Interception[]{new Interception(new UUID(4, 7), 24, Vec3d.ZERO, 1),
                new Interception(id, 19, Vec3d.ZERO, 1), new Interception(id, 24, new Vec3d(0, 3, 0), 1)}) {
            assertFalse(new Snapshot(new Marker(Kind.CHARGE, next.marker().direction(), invalid),
                    null, null, null, 2, false).blendsFrom(old));
        }
    }

    @Test
    void crowdedLayout() {
        long[] times = new long[400];
        var layout = new HudLayout();
        for (int i = -200; i < times.length; i++) {
            long start = System.nanoTime();
            int[] visible = {0};
            for (int k = 0; k < 128; k++) {
                var p = new AimProjection.Pixel(160 + (k % 16) * 4, 90 + k / 16 * 5);
                layout.add(new UUID(1, k), HudLayout.Layer.NORMAL, 0,
                        java.util.List.of(HudLayout.Shape.square(p.x(), p.y(), 5)), () -> visible[0]++);
            }
            layout.render();
            if (i >= 0) times[i] = System.nanoTime() - start;
            assertTrue(visible[0] > 0);
        }
        Arrays.sort(times);
        System.out.printf("layout ns %d %d%n", times[200], times[379]);
    }
}
