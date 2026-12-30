package com.oneswap.core;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class ArrowBallisticsTest {
    private static final Vec3d EYE = new Vec3d(2, 65.52, -8);

    @Test
    void simulatedArrowsMeetMovingTargetsBetweenTicks() {
        for (double speed : new double[] {1.8, 3, 3.15F}) {
            for (double x : new double[] {-0.2, 0, 0.18}) {
                for (double y : new double[] {-0.33, 0, 0.2}) {
                    Vec3d carry = speed > 3 ? Vec3d.ZERO : new Vec3d(0.1, -0.03, 0.04);
                    verify(new ArrowBallistics(EYE, carry, speed), new Vec3d(9, 68, 22), new Vec3d(x, y, -0.07));
                }
            }
        }
        verify(new ArrowBallistics(EYE, Vec3d.ZERO, 3), new Vec3d(2, 69, 87), Vec3d.ZERO);
    }

    @Test
    void lessDrawNeedsMoreElevationAndLead() {
        var target = new Vec3d(2, 65, 27);
        var motion = new Vec3d(0.2, 0, 0);
        var full = new ArrowBallistics(EYE, Vec3d.ZERO, 3).solve(i -> target.add(motion.multiply(i)));
        var partial = new ArrowBallistics(EYE, Vec3d.ZERO, 1.8).solve(i -> target.add(motion.multiply(i)));
        assertNotNull(full);
        assertNotNull(partial);
        assertTrue(full.ticks() < partial.ticks());
        assertTrue(full.direction().x < partial.direction().x);
        assertTrue(full.direction().y < partial.direction().y);
        assertNull(new ArrowBallistics(EYE, Vec3d.ZERO, 0.3).solve(i -> target.add(motion.multiply(i))));
        assertNull(new ArrowBallistics(EYE, Vec3d.ZERO, 3).solve(i -> EYE.add(motion.multiply(i))));
    }

    @Test
    void obstacleRejectsPathAndLastSegmentEndsAtImpact() {
        var arrow = new ArrowBallistics(EYE, Vec3d.ZERO, 3);
        var target = new Vec3d(2, 65, 27);
        var solution = arrow.solve(i -> target);
        assertNotNull(solution);
        assertFalse(arrow.clear(solution, (a, b) -> b.z < 10));
        var trace = new ArrayList<Vec3d>();
        assertTrue(arrow.clear(solution, (a, b) -> trace.add(b)));
        assertEquals((int) Math.ceil(solution.ticks()), trace.size());
        assertEquals(0, target.distanceTo(trace.getLast()), 1e-5);
    }

    private void verify(ArrowBallistics arrow, Vec3d target, Vec3d motion) {
        var shot = arrow.solve(i -> target.add(motion.multiply(i)));
        assertNotNull(shot);
        assertEquals(1, shot.direction().length(), 1e-7);
        Vec3d position = arrow.origin();
        Vec3d velocity = arrow.carry().add(shot.direction().multiply(arrow.speed()));
        for (double remaining = shot.ticks(); remaining > 0; remaining -= 1) {
            position = position.add(velocity.multiply(Math.min(remaining, 1)));
            velocity = velocity.multiply(0.99F).add(0, -0.05, 0);
        }
        Vec3d intercept = target.add(motion.x * shot.ticks(), motion.y * shot.ticks(), motion.z * shot.ticks());
        assertEquals(0, position.distanceTo(intercept), 1e-5);
    }
}
