package com.oneswap.core;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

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
    void candidateEnvelopeIncludesMovementAfterImmediateDetachment() {
        Vec3d v = new Vec3d(1, -0.1, 0);
        var frame = new PlayerPath.Frame(Box.of(Vec3d.ZERO, 0.6, 0.6, 0.6), Vec3d.ZERO, v, v, false, true);
        var glide = new PlayerPath(frame, (step, tick) -> new Vec3d(0, -1, 0), (b, step) -> step);
        var bounds = DiveForecast.corridor(glide, 2, Vec3d.ZERO, 3);
        assertTrue(bounds.contains(new Vec3d(8, -12, 0)));
        assertFalse(bounds.contains(new Vec3d(18, -12, 0)));
    }
}
