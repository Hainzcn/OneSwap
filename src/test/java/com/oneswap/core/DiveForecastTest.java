package com.oneswap.core;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DiveForecastTest {
    @Test
    void lastFeasibleFoldMustLeaveAnAirborneAttackTickAndClearLineOfSight() {
        var feet = new Vec3d[91];
        Arrays.fill(feet, Vec3d.ZERO);
        Box box = new Box(-0.4, 0, -0.4, 0.4, 1.8, 0.4);
        var target = new TargetTrack.Forecast(null, t -> feet[t], 0.8, 1.8, false);
        var id = new UUID(3, 2);
        var reached = new DiveForecast.Branch(new MaceReach(List.of(new Vec3d(0, 4, 0)), 3, -1), true);
        var tooHigh = new DiveForecast.Branch(new MaceReach(List.of(new Vec3d(0, 7, 0)), 3, -1), true);
        var option = DiveForecast.nextWindow(id, 6, box, target, 6, t -> t > 4 ? tooHigh : reached, (a, b) -> true);
        assertEquals(4, option.lastDetach());
        assertEquals(5, option.enter());
        assertNull(DiveForecast.nextWindow(id, 6, box, target, 6, t -> reached, (a, b) -> false));
        assertNull(DiveForecast.nextWindow(id, 6, box, target, 0, t -> null, (a, b) -> true));
        Arrays.setAll(feet, t -> new Vec3d(t, 0, 0));
        var moving = DiveForecast.nextWindow(id, 6, box, target, 6, t -> reached, (a, b) -> true);
        assertTrue(moving.lastDetach() < 4);
    }

    @Test
    void neverBridgesGapsInTheSetOfFeasibleReleaseTicks() {
        var target = new TargetTrack.Forecast(null, t -> Vec3d.ZERO, 1, 2, false);
        var box = new Box(-0.5, 0, -0.5, 0.5, 2, 0.5);
        var hit = new DiveForecast.Branch(new MaceReach(List.of(new Vec3d(0, 4, 0)), 3, -1), true);
        var id = new UUID(0, 3);
        for (int mask = 0; mask < 256; mask++) {
            int bits = mask;
            var window = DiveForecast.nextWindow(id, 3, box, target, 7,
                    t -> (bits & 1 << t) != 0 ? hit : null, (eye, center) -> true);
            if (mask == 0) {
                assertNull(window);
                continue;
            }
            int first = Integer.numberOfTrailingZeros(bits);
            int last = first + Integer.numberOfTrailingZeros(~(bits >>> first)) - 1;
            assertEquals(first, window.firstDetach());
            assertEquals(last, window.lastDetach());
            assertEquals(last + 1, window.enter());
            assertEquals(last + 1, window.exit());
        }
    }

    @Test
    void pruningPreservesReleaseAndAttackWindowsForMovingTargetsAndWallSlides() {
        var id = new UUID(0, 42);
        var feet = new Vec3d(0, 40, 0);
        var v = new Vec3d(1.2, -0.55, 0.18);
        var body = Box.of(feet.add(0, 0.3, 0), 0.6, 0.6, 0.6);
        var glide = new PlayerPath(new PlayerPath.Frame(body, feet, v, v, false, true),
                (step, t) -> step, (b, step) -> step);
        int last = 60, hits = 0, exact = 0, filtered = 0;
        for (var steer : List.of(Vec3d.ZERO, new Vec3d(0.026, 0, 0), new Vec3d(-0.019, 0, -0.017))) {
            var bounds = DiveForecast.corridor(glide, last, steer, 3, 1.62);
            var branches = new DiveForecast.Branch[last + 1];
            for (int wait = 0; wait <= last; wait++) {
                var start = glide.at(wait).feet();
                var standing = Box.of(start.add(0, 0.9, 0), 0.6, 1.8, 0.6);
                var frame = new PlayerPath.Frame(standing, start.add(0, 1.62, 0), v, v, false, true);
                var path = new PlayerPath(frame, PlayerPath.falling(0.08, steer), (box, step) ->
                        new Vec3d(Math.min(step.x, Math.max(0, start.x + 7.3 - box.maxX)),
                                Math.max(-box.minY, step.y), step.z));
                var eyes = new ArrayList<Vec3d>();
                for (int tick = 1; tick + wait <= PlayerPath.HORIZON && !path.at(tick).grounded(); tick++) {
                    var eye = path.at(tick).eye();
                    assertTrue(bounds.releases()[wait].contains(eye));
                    eyes.add(eye);
                }
                branches[wait] = new DiveForecast.Branch(new MaceReach(eyes, 3, -1), true);
            }
            for (int x = -3; x <= 90; x += 3) {
                for (double dx : new double[]{-0.22, 0, 0.26}) {
                    var base = new Vec3d(x, 0, x * 0.15);
                    var box = Box.of(base.add(0, 0.9, 0), 0.6, 1.8, 0.6);
                    var target = new TargetTrack.Forecast(null, t -> base.add(dx * t, 0, Math.sin(t / 8.0)), 0.6, 1.8, false);
                    var swept = target.swept(box, PlayerPath.HORIZON);
                    var full = DiveForecast.nextWindow(id, 42, box, target, last, i -> branches[i], (a, b) -> true);
                    if (full != null) {
                        hits++;
                        assertTrue(bounds.candidate(swept, Vec3d.ZERO));
                    }
                    var pruned = DiveForecast.nextWindow(id, 42, box, target, last,
                            i -> bounds.releases()[i].intersects(swept) ? branches[i] : null, (a, b) -> true);
                    assertEquals(full, pruned);
                    for (var release : bounds.releases()) {
                        exact++;
                        if (release.intersects(swept)) filtered++;
                    }
                }
            }
        }
        assertTrue(hits > 50);
        assertTrue(filtered < exact / 2);
        System.out.printf("fold bounds: valid=%d eligible=%d total=%d%n", hits, filtered, exact);
    }

    @Test
    void candidateEnvelopeIncludesMovementAfterImmediateDetachment() {
        Vec3d v = new Vec3d(1, -0.1, 0);
        var frame = new PlayerPath.Frame(Box.of(Vec3d.ZERO, 0.6, 0.6, 0.6), Vec3d.ZERO, v, v, false, true);
        var glide = new PlayerPath(frame, (step, tick) -> new Vec3d(0, -1, 0), (b, step) -> step);
        var bounds = DiveForecast.corridor(glide, 2, Vec3d.ZERO, 3, 1.62);
        assertTrue(bounds.candidate(Box.of(new Vec3d(8, -12, 0), 0.6, 1.8, 0.6), Vec3d.ZERO));
        assertTrue(bounds.candidate(Box.of(new Vec3d(8, 10, 0), 0.6, 1.8, 0.6), Vec3d.ZERO));
        assertFalse(bounds.candidate(Box.of(new Vec3d(18, -12, 0), 0.6, 1.8, 0.6), Vec3d.ZERO));
    }
}
