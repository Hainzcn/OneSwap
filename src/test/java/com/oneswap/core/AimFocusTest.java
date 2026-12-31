package com.oneswap.core;

import com.oneswap.core.TargetScan.Candidate;
import com.oneswap.core.ThreatAwareness.State;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.oneswap.core.AimFocus.State.*;
import static org.junit.jupiter.api.Assertions.*;

class AimFocusTest {
    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);
    private final AimFocus focus = new AimFocus();
    private final AttackMemory memory = new AttackMemory();
    private final Map<UUID, SecondaryAim.Solution> solutions = new HashMap<>();
    private Set<UUID> locks = Set.of();
    private int tick;
    private double charge = 1;

    private Candidate mob(UUID id, double angle, boolean hover) {
        return new Candidate(id, null, TargetScan.Kind.MONSTER, true, false, id.equals(B) ? State.RED : State.NONE,
                id.equals(A) ? 12 : 40, angle, true, hover, false, false);
    }

    private static Vec3d look(double degrees) {
        return new Vec3d(0, Math.sin(Math.toRadians(degrees)), Math.cos(Math.toRadians(degrees)));
    }

    private static SecondaryAim.Solution aim(double degrees) {
        return new SecondaryAim.Solution(look(degrees).multiply(25), look(degrees), 10);
    }

    private Candidate step(double angle, UUID hit, Candidate... targets) {
        var first = hit == null ? null : new ProjectilePath.Hit(ProjectilePath.Type.ENTITY, hit, look(angle), 5);
        var trace = new ProjectilePath.Trace(first, List.of(), Map.of(), 3);
        var input = new AimFocus.Observation(Vec3d.ZERO, look(angle), charge, solutions, trace, null);
        var pool = focus.shortlist(List.of(targets), locks, memory, tick, Set.of());
        return focus.select(pool, locks, input, memory, tick++, Set.of(), 3).main();
    }

    @Test
    void depthBandsSurviveCrowdsAndManualMarksCompeteOnlyWithEachOther() {
        List<Candidate> crowd = new ArrayList<>();
        for (int i = 1; i < 24; i++) {
            var id = new UUID(0, i);
            crowd.add(new Candidate(id, null, TargetScan.Kind.MONSTER, true, false, State.NONE,
                    i == 23 ? 60 : i == 22 ? 30 : 8, 0, true, i == 1, false, false));
            solutions.put(id, aim(0));
        }
        var pool = focus.shortlist(crowd, Set.of(), memory, 1, Set.of());
        assertEquals(Set.of(8.0, 30.0, 60.0), pool.stream().map(Candidate::distance).collect(java.util.stream.Collectors.toSet()));
        var near = crowd.getFirst();
        var middle = crowd.get(21);
        var far = crowd.getLast();
        locks = Set.of(near.id(), middle.id());
        assertSame(near, step(0, null, near, middle, far));
        for (int t = 0; t < 26; t++) step(0, null, near, middle, far);
        assertSame(middle, step(0, null, near, middle, far));
        assertEquals(LOCKED, focus.state());
        assertSame(near, step(0, near.id(), near, far));
        for (int t = 0; t < 30; t++) step(t * 0.5, null, near, far);
        assertTrue(focus.concentration() < 0.3);
        step(-15, null, near);
        assertEquals(0, focus.concentration());
    }

    @Test
    void stableDepthReplay() {
        solutions.put(A, aim(0));
        solutions.put(B, aim(0));
        var near = mob(A, 0, true);
        var far = mob(B, 0, false);
        int switches = 0, transfer = -1;
        UUID last = null;
        for (int t = 0; t < 40; t++) {
            UUID id = step(0, null, near, far).id();
            if (last != null && !last.equals(id)) switches++;
            if (transfer < 0 && id.equals(B)) transfer = t;
            last = id;
        }
        assertEquals(1, switches);
        assertTrue(transfer >= 10 && transfer < 24);
        System.out.printf("depth transfer %d switches %d%n", transfer, switches);
    }

    @Test
    void liftingPastDistantRedMobKeepsNearTarget() {
        solutions.put(A, aim(7));
        solutions.put(B, aim(16));
        charge = 0;
        assertEquals(A, step(0, null, mob(A, 0, true), mob(B, 7, false)).id());
        for (int t = 1; t <= 12; t++) {
            charge = Math.min(1, t / 8.0);
            int pitch = Math.min(t, 7);
            assertEquals(A, step(pitch, t >= 6 ? A : null,
                    mob(B, 7 - pitch, pitch >= 6), mob(A, pitch, false)).id());
        }
        assertEquals(STEADY, focus.state());
    }

    @Test
    void actualTrajectoryBeatsDirectBodyOnAcquisition() {
        solutions.put(A, aim(7));
        solutions.put(B, aim(16));
        assertEquals(A, step(7, A, mob(B, 0, true), mob(A, 7, false)).id());
    }

    @Test
    void passingBlockerDoesNotStealSteadyAim() {
        solutions.put(B, aim(0));
        for (int t = 0; t < 6; t++) step(0, B, mob(B, 5, false));
        assertEquals(STEADY, focus.state());
        solutions.put(A, aim(0));
        for (int t = 0; t < 8; t++) {
            assertEquals(B, step(0, A, mob(A, 0, true), mob(B, 5, false)).id());
        }
    }

    @Test
    void deliberateMoveToSecondaryAimSwitchesAfterThreeTicks() {
        solutions.put(A, aim(0));
        solutions.put(B, aim(9));
        var a = mob(A, 9, false);
        var b = mob(B, 4, false);
        for (int t = 0; t < 5; t++) step(0, A, mob(A, 0, true), b);
        assertEquals(A, step(9, B, a, b).id());
        assertEquals(A, step(9, B, a, b).id());
        assertEquals(B, step(9, B, a, b).id());
        assertEquals(A, step(-5, A, mob(A, 0, true), mob(B, 14, false)).id());
    }

    @Test
    void searchAndLostGraceNeverDrawHiddenSolutions() {
        var a = mob(A, 10, false);
        assertNull(step(0, null, a));
        assertEquals(CONFIRM, focus.state());
        assertSame(a, step(0, null, a));
        assertEquals(TRACK, focus.state());
        var b = mob(B, 0, true);
        for (int i = 0; i < 10; i++) {
            assertNull(step(0, B, b));
            assertEquals(LOST, focus.state());
        }
        assertSame(b, step(0, B, b));
        assertNull(step(0, null));
        assertSame(b, step(0, null, b));
        focus.reset();
        assertNull(focus.current());
        assertEquals(SEARCH, focus.state());
    }

    @Test
    void marksAccumulateAndOnlyAVisiblePrimaryControlsFocus() {
        var manual = new TargetLock();
        manual.begin(Set.of(A), 0, true);
        manual.finish();
        var a = mob(A, 40, false);
        var b = mob(B, 0, true);
        locks = manual.selected();
        for (int i = 0; i < 12; i++) assertSame(a, step(0, B, b, a));
        assertEquals(LOCKED, focus.state());
        manual.begin(Set.of(B), 1, true);
        manual.finish();
        assertEquals(Set.of(A, B), manual.selected());
        locks = manual.selected();
        for (int i = 0; i < 4; i++) step(0, B, b, a);
        assertSame(b, step(0, B, b, a));
        assertSame(a, step(0, null, a));
        assertNull(step(0, null));
    }

    @Test
    void attackMemoryDecaysIndependentlyAndAllowsRecentPassiveTargets() {
        var a = new Candidate(A, null, TargetScan.Kind.FRIEND, true, false, State.NONE, 12, 4, true, false, false, false);
        assertTrue(focus.shortlist(List.of(a), Set.of(), memory, 0, Set.of()).isEmpty());
        memory.intent(A, 0);
        assertEquals(List.of(a), focus.shortlist(List.of(a), Set.of(), memory, 1, Set.of()));
        assertTrue(memory.strength(A, 20) < memory.strength(A, 1));
        assertEquals(0, memory.strength(A, 40));
        memory.damage(A, 41);
        memory.intent(A, 43);
        assertTrue(memory.strength(A, 120) > 0);
        memory.prune(121);
        assertEquals(0, memory.strength(A, 121));
    }

    @Test
    void closestApproachIsClippedAtFirstCollision() {
        var box = new Box(1, -1, 2, 2, 1, 3);
        var step = new Vec3d(0, 0, 4);
        var clear = ProjectilePath.closest(null, box, Vec3d.ZERO, step, 3, 1);
        assertEquals(1, clear.distance(), 1e-6);
        assertEquals(3.5, clear.time(), 0.001);
        var blocked = ProjectilePath.closest(null, box, Vec3d.ZERO, step, 3, 0.25);
        assertEquals(Math.sqrt(2), blocked.distance(), 1e-6);
        assertEquals(3.25, blocked.time(), 1e-6);
        assertSame(clear, ProjectilePath.closest(clear, box, Vec3d.ZERO, step, 4, 0.25));
    }

    @Test
    void crowdSelectionIsBoundedAndStable() {
        for (int count : new int[] {10, 50, 100, 200}) {
            var targets = new ArrayList<Candidate>();
            for (int i = 1; i <= count; i++) {
                UUID id = new UUID(0, i);
                targets.add(mob(id, i * 0.1, i == 1));
                solutions.put(id, aim(i));
            }
            var pool = focus.shortlist(targets, Set.of(A), memory, 0, Set.of());
            assertEquals(8, pool.size());
            assertEquals(pool, focus.shortlist(targets.reversed(), Set.of(A), memory, 0, Set.of()));
            var input = new AimFocus.Observation(Vec3d.ZERO, look(0), 1, solutions, ProjectilePath.Trace.EMPTY, null);
            for (int limit : new int[] {0, 3, 7}) {
                var selection = focus.select(pool, Set.of(A), input, memory, 0, Set.of(), limit);
                assertEquals(A, selection.main().id());
                assertEquals(limit, selection.others().size());
                assertFalse(selection.others().contains(selection.main()));
            }
        }
    }

    @Test
    void lowSpeedArcCanHitNearMobWhileStraightRayEntersDistantBox() {
        var arrow = new ArrowBallistics(Vec3d.ZERO, Vec3d.ZERO, 1.2);
        var center = new Vec3d(0, 0, 12);
        var near = SecondaryAim.predict(arrow, center, Vec3d.ZERO);
        assertNotNull(near);
        var far = near.direction().multiply(38);
        var box = Box.of(far, 0.6, 1.8, 0.6);
        assertEquals(0, Targeting.angle(Vec3d.ZERO, near.direction(), box));
        var front = Box.of(center, 0.6, 1.8, 0.6);
        double error = Targeting.angle(Vec3d.ZERO, near.direction(), front);
        assertTrue(error > 0);
        var velocity = near.direction().multiply(arrow.speed());
        var from = Vec3d.ZERO;
        ProjectilePath.Hit hit = null;
        for (int t = 0; t < 30 && hit == null; t++) {
            var to = from.add(velocity);
            hit = ProjectilePath.nearer(null, from, to, t, A, front, Vec3d.ZERO);
            hit = ProjectilePath.nearer(hit, from, to, t, B, box, Vec3d.ZERO);
            velocity = ArrowBallistics.nextVelocity(velocity);
            from = to;
        }
        assertNotNull(hit);
        assertEquals(A, hit.entity());
        charge = 0.4;
        solutions.put(A, near);
        step(0, null, mob(A, 0, true));
        double pitch = Math.toDegrees(Math.asin(near.direction().y));
        for (int i = 0; i < 12; i++) {
            assertEquals(A, step(pitch, hit.entity(), mob(A, error, false), mob(B, 0, true)).id());
        }
    }

    @Test
    void failedChallengerMustRestartAndLockedTargetsNeedRealSight() {
        var a = mob(A, 0, true);
        var b = mob(B, 0, true);
        solutions.put(A, aim(0));
        solutions.put(B, aim(10));
        step(0, A, a);
        var away = mob(A, 10, false);
        assertSame(away, step(10, B, away, b));
        assertSame(away, step(10, B, away, b));
        assertSame(a, step(0, A, a));
        assertSame(away, step(10, B, away, b));
        locks = Set.of(B);
        var hidden = new Candidate(B, null, TargetScan.Kind.MONSTER, true, false, State.RED, 15, 0, false, false, false, false);
        assertSame(a, step(0, A, a, hidden));
        assertSame(b, step(0, A, a, b));
        assertEquals(LOCKED, focus.state());
    }
}
