package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AimAssistTest {
    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);

    private TargetScan.Candidate candidate(UUID id, boolean enemy, boolean red, boolean visible, double angle) {
        return new TargetScan.Candidate(id, null, TargetScan.Kind.MONSTER, enemy, false, red,
                12, angle, visible, false, false, null);
    }

    private TargetScan.Candidate aim(List<TargetScan.Candidate> pool, UUID lock, UUID prior, int degrees) {
        var cfg = OneSwapConfig.defaults();
        cfg.assistAngle = degrees;
        return AimAssist.select(pool, lock == null ? Set.of() : Set.of(lock), prior, AimAssist.Mode.BOW, cfg,
                a -> { throw new AssertionError("bow checked melee reach"); });
    }

    @Test
    void onlyHandsFreeSmashesIgnoreAngleAndPrioritizeAnUnobstructedReachableMark() {
        var cfg = OneSwapConfig.defaults();
        var far = candidate(A, true, false, true, 0);
        var behind = candidate(B, true, false, true, 179);
        var both = Set.of(A, B);
        assertNull(AimAssist.select(List.of(behind), both, null, AimAssist.Mode.SMASH, cfg, a -> true));
        cfg.assistKeyRequired = false;
        assertNull(AimAssist.select(List.of(behind), both, null, AimAssist.Mode.BOW, cfg, a -> true));
        assertSame(behind, AimAssist.select(List.of(far, behind), both, A, AimAssist.Mode.SMASH, cfg, a -> a == behind));
        assertNull(AimAssist.select(List.of(behind), Set.of(A), null, AimAssist.Mode.SMASH, cfg, a -> true));
        assertNull(AimAssist.select(List.of(candidate(A, true, true, false, 0), candidate(B, false, true, true, 0)),
                both, null, AimAssist.Mode.SMASH, cfg, a -> true));
    }

    @Test
    void bowPreviewUsesFilteredMotionAndTheCorrectedLaunchDirection() {
        var feet = new Vec3d(0, -0.9, 30);
        var velocity = new Vec3d(0.3, 0, 0);
        var path = TargetTrack.predict(feet, velocity, 0, 0, null, (v, offset) -> v);
        var track = new TargetTrack.Forecast(null, path, 0.6, 1.8, false);
        var arrow = new ArrowBallistics(Vec3d.ZERO, Vec3d.ZERO, 3);
        var solution = arrow.solve(track::center);
        var look = new Vec3d(0, 0, 1);
        var prediction = new ArrowAim.Prediction(track, solution, null, new AimSolution(solution.direction(), 0, 1, 0));
        var launch = ProjectilePath.Launch.of(look, A, prediction);
        var body = launch.body(A, Box.of(new Vec3d(-1, 0, 30), 0.6, 1.8, 0.6), Vec3d.ZERO, null);
        assertEquals(0, body.at(0).getCenter().distanceTo(track.center(0)), 1e-9);
        assertEquals(0, body.at(10).getCenter().distanceTo(track.center(10)), 1e-9);
        var from = arrow.origin();
        var step = launch.direction().multiply(arrow.speed());
        ProjectilePath.Hit hit = null;
        for (int t = 0; t < 20 && hit == null; t++) {
            var to = from.add(step);
            hit = ProjectilePath.nearer(null, from, to, t, A, body.at(t), body.step(t));
            from = to;
            step = ArrowBallistics.nextVelocity(step);
        }
        assertNotNull(hit);
        assertEquals(A, hit.entity());
        var fallback = ProjectilePath.Launch.of(look, A, null);
        assertEquals(look, fallback.direction());
        assertNull(fallback.target());
    }

    @Test
    void enemyTypeAloneCannotOptInAndConesIncludeTheBoundary() {
        var plain = candidate(A, true, false, true, 0);
        var edge = candidate(B, true, true, true, 5);
        var pool = List.of(plain, edge);
        assertSame(edge, aim(pool, null, A, 5));
        assertNull(aim(pool, null, B, 4));
        assertSame(plain, aim(pool, A, B, 5));
        assertNull(aim(List.of(candidate(A, true, false, true, 5.01)), A, null, 5));
    }

    @Test
    void noAssistThroughWallsOrForTeammatesEvenIfLocked() {
        var hidden = candidate(A, true, true, false, 1);
        var team = candidate(B, false, true, true, 0);
        assertNull(aim(List.of(hidden, team), A, B, 5));
        assertNull(aim(List.of(hidden, team), B, A, 5));
    }

    @Test
    void retainWithinConeUnlessManualLockTakesPriority() {
        var first = candidate(A, true, true, true, 4);
        var near = candidate(B, true, true, true, 1);
        var pool = List.of(first, near);
        assertSame(near, aim(pool, null, null, 5));
        assertSame(first, aim(pool, null, A, 5));
        assertSame(near, aim(pool, B, A, 5));
        assertSame(near, aim(pool, A, A, 3));
    }

    @Test
    void aimUsesTheClosestHitboxEdge() {
        var eye = Vec3d.ZERO;
        var look = new Vec3d(0, 0, 1);
        assertEquals(0, Targeting.angle(eye, look, new Box(-1, -1, 8, 1, 1, 10)));
        assertTrue(Targeting.angle(eye, look, new Box(0.8, -1, 8, 3, 1, 10)) < 5);
        assertTrue(Targeting.angle(eye, look, new Box(1, -1, 8, 3, 1, 10)) > 5);
    }

    @Test
    void invalidatedBowFocusCannotBeTransferredToAnotherEntity() {
        var focus = new AimAssist.Focus(AimAssist.Mode.BOW, A, 34);
        assertTrue(focus.matches(34, A));
        assertFalse(focus.matches(34, B));
        assertFalse(focus.matches(57, A));
    }

    @Test
    void exactlyOneStrikePerDescentAndNeverDuringGlideOrOutsideReach() {
        var descent = new AimAssist.Descent();
        descent.update(true);
        assertFalse(descent.ready(true, true));
        assertFalse(descent.ready(false, false));
        assertTrue(descent.ready(false, true));
        descent.strike();
        for (int i = 0; i < 10; i++) {
            descent.update(true);
            assertFalse(descent.ready(false, true));
        }
        descent.update(false);
        descent.update(true);
        assertTrue(descent.ready(false, true));
    }

    @Test
    void predictionPrecedesOneReleaseAndAlwaysRestoresTheOriginalAngles() {
        var before = new HotbarUse.Aim(20f, 10);
        var predicted = HotbarUse.Aim.toward(new Vec3d(1, 1, 0));
        assertEquals(-90f, predicted.yaw());
        assertEquals(-45f, predicted.pitch());
        var events = new ArrayList<Object>();
        CombatInteraction.oriented(predicted, before, events::add, () -> events.add("release"));
        assertEquals(List.of(predicted, "release", before), events);
        events.clear();
        assertThrows(IllegalStateException.class, () -> CombatInteraction.oriented(predicted, before, events::add,
                () -> { throw new IllegalStateException(); }));
        assertEquals(List.of(predicted, before), events);
    }
}
