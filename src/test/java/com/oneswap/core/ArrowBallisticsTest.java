package com.oneswap.core;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import net.minecraft.util.math.Box;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class ArrowBallisticsTest {
    static final UUID TARGET = new UUID(8, 9);

    static ProjectilePath.Scene scene(TargetTrack.Forecast target, BiPredicate<Vec3d, Vec3d> open) {
        var bodies = target == null ? List.<ProjectilePath.Body>of() : List.of(ProjectilePath.Body.of(TARGET,
                Box.of(target.center(0), target.width(), target.height(), target.width()), Vec3d.ZERO, target));
        return new ProjectilePath.Scene(bodies, (a, b, tick) -> open.test(a, b) ? null
                : new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null, b, tick + 1));
    }

    static Predicate<Vec3d> clear(ArrowBallistics arrow, double ticks, BiPredicate<Vec3d, Vec3d> open) {
        var scene = scene(null, open);
        return direction -> scene.hit(arrow, direction, ticks, 0) == null;
    }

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
        assertFalse(clear(arrow, solution.ticks(), (a, b) -> b.z < 10).test(solution.direction()));
        var trace = new ArrayList<Vec3d>();
        assertTrue(clear(arrow, solution.ticks(), (a, b) -> trace.add(b)).test(solution.direction()));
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
