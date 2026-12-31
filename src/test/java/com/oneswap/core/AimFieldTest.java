package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ThreatAwareness.State;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;

import static com.oneswap.core.ArrowBallisticsTest.*;
import static org.junit.jupiter.api.Assertions.*;

class AimFieldTest {
    private static final BiPredicate<Vec3d, Vec3d> CLEAR = (a, b) -> true;
    private static final RangedShot BOW = new RangedShot(RangedShot.Weapon.BOW, 20, 0, Vec3d.ZERO, Vec3d.ZERO);

    @BeforeAll
    static void registries() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    private TargetTrack.Forecast target(double distance, double vx, double turn) {
        Vec3d feet = new Vec3d(0, -0.9, distance), velocity = new Vec3d(vx, 0, 0);
        var estimate = new MotionFilter.Estimate(feet, velocity, 0.0003, 0, 0.00003, turn, false);
        return new TargetTrack.Forecast(estimate, TargetTrack.predict(feet, velocity, 0, 0, null, (v, p) -> v), 0.6, 1.8, false);
    }

    private AimField field(TargetTrack.Forecast target, boolean shield, BiPredicate<Vec3d, Vec3d> clear) {
        var shot = BOW.projectile().solve(target::center);
        assertNotNull(shot);
        return AimField.compute(BOW, AimModel.of(BOW.projectile(), shot, target), shot, shield,
                clear(BOW.projectile(), shot.ticks(), clear));
    }

    private AimSolution solve(TargetTrack.Forecast target, BiPredicate<Vec3d, Vec3d> clear) {
        var arrow = BOW.projectile();
        var hit = arrow.solve(target::center);
        return AimSolution.solve(AimModel.of(arrow, hit, target), hit, target, clear(arrow, hit.ticks(), clear));
    }

    private float peak(AimField field) {
        float peak = 0;
        for (int y = 0; y < AimField.SIZE; y++) {
            for (int x = 0; x < AimField.SIZE; x++) peak = Math.max(peak, field.score(x, y));
        }
        return peak;
    }

    @Test
    void unreliableLongShotsStayDimAndShieldReducesHeatScore() {
        var stable = field(target(15, 0, 0), false, CLEAR);
        var distant = field(target(80, 0.23, 0.7), false, CLEAR);
        assertTrue(peak(stable) > 0.9);
        assertTrue(peak(distant) < 0.2);
        assertTrue(peak(field(target(15, 0, 0), true, CLEAR)) <= 0.21);
        assertEquals(peak(stable), stable.score(AimField.SIZE / 2, AimField.SIZE / 2));
    }

    @Test
    void obstructionRequiresAReachableOffsetAndResetsOnlyAimInterpolation() {
        var enemy = target(20, 0, 0);
        BiPredicate<Vec3d, Vec3d> wall = (a, b) -> b.z < 8;
        BiPredicate<Vec3d, Vec3d> half = (a, b) -> b.z < 8 || b.x > 0.01;
        assertEquals(0, peak(field(enemy, false, wall)));
        assertNull(solve(enemy, wall));
        var partial = field(enemy, false, half);
        assertTrue(peak(partial) > 0.25);
        assertEquals(0, partial.score(AimField.SIZE / 2, AimField.SIZE / 2));
        assertFalse(partial.compatible(field(enemy, false, CLEAR)));
        var open = solve(enemy, CLEAR);
        var side = solve(enemy, half);
        assertTrue(side.direction().x > 0);
        assertTrue(side.radius() < open.radius());
        var original = preview(open, 3, 1, false);
        var changed = preview(side, 3, 1, false);
        assertFalse(changed.blendsFrom(original));
        assertTrue(changed.tracksFrom(original));
        assertFalse(changed.tracksFrom(preview(open, 4, 1, false)));
        assertFalse(preview(open, 3, 1, true).tracksFrom(original));
    }

    private ArrowAim preview(AimSolution aim, int id, double charge, boolean snap) {
        return new ArrowAim(id, new java.util.UUID(0, id), RangedShot.Weapon.BOW, charge, 6, aim, snap, null,
                Vec3d.ZERO, List.of(), List.of());
    }

    private ArrowAim drawing(int ticks, double distance, BiPredicate<Vec3d, Vec3d> clear) {
        var bow = new RangedShot(RangedShot.Weapon.BOW, ticks, 0, new Vec3d(0, 0.62, 0), Vec3d.ZERO);
        var enemy = target(distance, 0, 0);
        var solution = bow.projectile().solve(enemy::center);
        if (solution == null) {
            return null;
        }
        var model = AimModel.of(bow.projectile(), solution, enemy);
        var aim = AimSolution.solve(model, solution, enemy, clear(bow.projectile(), solution.ticks(), clear));
        if (aim == null) return null;
        return new ArrowAim(3, new java.util.UUID(0, 3), bow.weapon(), bow.charge(), solution.ticks(), aim, false,
                ArrowAim.nextDrawAxis(bow, enemy), enemy.centerAt(solution.ticks()), List.of(), List.of());
    }

    @Test
    void earlyDrawKeepsContinuousAimThroughLargePitchChanges() {
        int largeSteps = 0;
        for (int distance : new int[] {3, 5, 10, 15, 20, 30, 40, 60, 80, 96}) {
            ArrowAim old = null;
            for (int tick = 1; tick <= 20; tick++) {
                var now = drawing(tick, distance, CLEAR);
                if (old != null) {
                    assertNotNull(now);
                    double dot = old.solution().direction().dotProduct(now.solution().direction());
                    if (dot < 0.995) {
                        largeSteps++;
                    }
                    assertTrue(now.blendsFrom(old), "distance=" + distance + ", tick=" + tick);
                }
                old = now;
            }
            assertNotNull(old);
            assertNull(old.nextDrawAxis());
        }
        assertTrue(largeSteps >= 5);
    }

    @Test
    void drawingOnFlatGround() {
        for (int distance : new int[] {3, 5, 10, 15, 20, 30, 40, 60, 80, 96}) {
            ArrowAim old = null;
            for (int tick = 3; tick <= 20; tick++) {
                var now = drawing(tick, distance, (a, b) -> b.y > -0.9);
                if (old != null) {
                    assertTrue(now.blendsFrom(old), "distance=" + distance + ", tick=" + tick);
                }
                old = now;
            }
        }
    }

    @Test
    void drawCompensationDoesNotBridgeNewShotsOrObstructions() {
        var early = drawing(9, 20, CLEAR);
        var later = drawing(10, 20, CLEAR);
        assertTrue(later.blendsFrom(early));
        assertFalse(early.blendsFrom(later));
        var edge = drawing(10, 20, (a, b) -> b.x >= 0);
        assertEquals(0, edge.solution().sample());
        assertTrue(edge.blendsFrom(early));
        var blocked = drawing(10, 20, (a, b) -> b.z < 5 || b.x > 0.01);
        assertTrue(blocked.solution().confidence() > 0);
        assertTrue(blocked.solution().sample() > 0);
        assertFalse(blocked.blendsFrom(early));
        assertFalse(drawing(10, 5, CLEAR).blendsFrom(early));
        var trident = new RangedShot(RangedShot.Weapon.TRIDENT, 5, 0, Vec3d.ZERO, Vec3d.ZERO);
        assertNull(ArrowAim.nextDrawAxis(trident, target(20, 0, 0)));
    }

    @Test
    void extentFollowsTheSingleAxisThresholdAndNeverExceedsGeometry() {
        for (double half : new double[]{0.05, 0.3, 0.6, 1.2}) {
            for (double sigma : new double[]{0.01, 0.2, 0.7, 2}) {
                double r = AimSolution.extent(half, sigma);
                double cutoff = 0.85 * AimModel.mass(0, half, sigma);
                assertTrue(r > 0 && r <= half);
                assertTrue(AimModel.mass(r, half, sigma) >= cutoff);
                double next = r + half / 512;
                assertTrue(next >= half - 1e-9 || AimModel.mass(next, half, sigma) < cutoff);
            }
        }
        var near = solve(target(18, 0, 0), CLEAR);
        var distant = solve(target(80, 0, 0), CLEAR);
        assertTrue(distant.radius() > 0 && distant.radius() < near.radius());
        assertTrue(near.confidence() > distant.confidence());
        var ready = preview(near, 5, 1, false);
        assertTrue(ready.blendsFrom(preview(near, 5, 1, false)));
        assertFalse(ready.blendsFrom(preview(near, 7, 1, false)));
        assertFalse(preview(near, 5, 1, true).blendsFrom(ready));
    }

    @Test
    void independentHeatCannotMoveTheAimOrBreakItsContinuity() {
        var enemy = target(25, 0.28, 0.9);
        var hit = BOW.projectile().solve(enemy::center);
        var aim = solve(enemy, CLEAR);
        assertEquals(hit.direction(), aim.direction());
        var shot = preview(aim, 3, 1, false);
        var cfg = OneSwapConfig.defaults();
        cfg.aimStats = true;
        var off = AimGuide.ranged(cfg, shot, () -> fail("Heat is disabled"));
        assertNull(off.heat());
        cfg.aimHeat = true;
        var on = AimGuide.ranged(cfg, shot, () -> field(enemy, true, CLEAR));
        assertNotNull(on.heat());
        cfg.heatOpacity = 0;
        var hidden = AimGuide.ranged(cfg, shot, () -> fail("Zero heat opacity"));
        assertNull(hidden.heat());
        assertEquals(off.marker(), on.marker());
        assertEquals(on.marker(), hidden.marker());
        assertSame(off.shot().solution(), on.shot().solution());
        assertTrue(on.blendsFrom(off));
        assertTrue(off.blendsFrom(on));
        assertEquals(aim, solve(enemy, CLEAR));
    }

    @Test
    void turnCanProduceSeparateContinueStopAndReversePeaks() {
        var changing = field(target(25, 0.28, 0.9), false, CLEAR);
        int peaks = 0;
        boolean rising = false;
        int row = AimField.SIZE / 2;
        for (int i = 1; i < AimField.SIZE; i++) {
            float value = changing.score(i, row);
            float before = changing.score(i - 1, row);
            if (value > before) {
                rising = true;
            } else if (value < before && rising) {
                if (before > 0.04) {
                    peaks++;
                }
                rising = false;
            }
        }
        assertTrue(peaks >= 2, "peaks=" + peaks);
    }

    private static PlayerPath.Frame moved(Vec3d step) {
        return new PlayerPath.Frame(null, step.add(0, 0.1, 0), step, step, false, true);
    }

    @Test
    void futureAimIncludesIncreasingChargeTargetAndShooterMovement() {
        var target = target(18, 0.18, 0);
        var bow = new RangedShot(RangedShot.Weapon.BOW, 12, 0, Vec3d.ZERO, Vec3d.ZERO);
        var now = ArrowAim.delayed(bow, target, 0, scene(target, CLEAR), TARGET);
        assertNotNull(now);
        for (int i = 0; i < 10; i++) {
            bow = bow.after(1, moved(Vec3d.ZERO));
        }
        var later = ArrowAim.delayed(bow, target, 10, scene(target, CLEAR), TARGET);
        assertNotNull(later);
        assertTrue(later.direction().y < now.direction().y);
        assertTrue(later.direction().x > now.direction().x);
        var moving = ArrowAim.delayed(bow.after(1, moved(new Vec3d(0.12, 0, 0))), target, 10, scene(target, CLEAR), TARGET);
        assertNotNull(moving);
        assertTrue(moving.direction().x < later.direction().x);
        assertNull(ArrowAim.delayed(bow, target, 10, scene(target, (a, b) -> b.z < 8), TARGET));
    }

    @Test
    void differentWeaponsRespectDrawTimeCarryAndImpactDamage() {
        Vec3d velocity = new Vec3d(0.3, 0, 0);
        var trident = new RangedShot(RangedShot.Weapon.TRIDENT, 9, 0, Vec3d.ZERO, velocity);
        assertEquals(0, trident.projectile().speed());
        assertEquals(2.5, trident.after(1, moved(velocity)).projectile().speed());
        assertEquals(velocity, trident.projectile().carry());
        var crossbow = new RangedShot(RangedShot.Weapon.CROSSBOW, 0, 0, Vec3d.ZERO, velocity);
        assertEquals(Vec3d.ZERO, crossbow.projectile().carry());
        assertEquals(3.15, crossbow.projectile().speed(), 1e-5);
        assertEquals(8, BOW.damage(3));
        assertTrue(BOW.damage(3) > BOW.damage(2));
        assertEquals(8, trident.damage(1));
    }

    @Test
    void trajectoryEndsExactlyAtFractionalInterceptBeyondPreview() {
        var enemy = target(60, 0.13, 0);
        double time = BOW.projectile().solve(enemy::center).ticks();
        assertTrue(time > 10);
        var path = ArrowAim.movement(enemy, time, p -> true);
        assertEquals(enemy.centerAt(time), path.getLast());
        assertTrue(ArrowAim.movement(enemy, time, p -> p.x < 1).isEmpty());
        var secondary = SecondaryAim.predict(BOW.projectile(), enemy.center(0), enemy.estimate().velocity());
        assertEquals(0, secondary.point().distanceTo(path.getLast()), 1e-6);
        assertFalse(clear(BOW.projectile(), secondary.ticks(), (a, b) -> false).test(secondary.direction()));
    }

    @Test
    void leadingKeepsFocusAndExtraPredictionsUseOnlyCenterPaths() {
        var enemy = target(30, 0.15, 0);
        var shot = BOW.projectile().solve(enemy::center);
        var rays = new AtomicInteger();
        var aim = solve(enemy, (a, b) -> {
            rays.incrementAndGet();
            return true;
        });
        assertEquals(Math.ceil(shot.ticks()), rays.get());
        var heatRays = new AtomicInteger();
        var last = preview(aim, 4, 1, false);
        var cfg = OneSwapConfig.defaults();
        cfg.aimHeat = true;
        var withHeat = AimGuide.ranged(cfg, last, () -> field(enemy, false, (a, b) -> {
            heatRays.incrementAndGet();
            return true;
        }));
        assertEquals(25 * Math.ceil(shot.ticks()), heatRays.get());
        assertEquals(aim.direction(), withHeat.marker().direction());
        var focus = new AimFocus();
        var held = new TargetScan.Candidate(last.target(), null, TargetScan.Kind.FRIEND, true, false, State.NONE,
                30, 32, true, false, false, false);
        var direct = new TargetScan.Candidate(last.target(), null, TargetScan.Kind.FRIEND, true, false, State.NONE,
                30, 0, true, true, false, false);
        var memory = new AttackMemory();
        var input = new AimFocus.Observation(Vec3d.ZERO, aim.direction(), 1, java.util.Map.of(),
                ProjectilePath.Trace.EMPTY, last);
        focus.select(List.of(direct), java.util.Set.of(), input, memory, 0, java.util.Set.of(), 0);
        assertSame(held, focus.select(List.of(held), java.util.Set.of(), input, memory, 1, java.util.Set.of(), 0).main());
        var away = new AimFocus.Observation(Vec3d.ZERO, aim.direction().negate(), 1, java.util.Map.of(),
                ProjectilePath.Trace.EMPTY, last);
        assertNull(focus.select(List.of(held), java.util.Set.of(), away, memory, 2, java.util.Set.of(), 0).main());
        for (int count : new int[] {0, 3, 7}) {
            var calls = new AtomicInteger();
            for (int i = 0; i < count; i++) {
                var result = SecondaryAim.predict(BOW.projectile(), enemy.center(0), enemy.estimate().velocity());
                assertTrue(clear(BOW.projectile(), result.ticks(), (a, b) -> { calls.incrementAndGet(); return true; }).test(result.direction()));
            }
            assertEquals(count * Math.ceil(shot.ticks()), calls.get());
            System.out.printf("targets=%d primarySegments=%d secondarySegments=%d optionalHeatSegments=%d%n",
                    count + 1, rays.get(), calls.get(), heatRays.get());
        }
    }

    @Test
    void secondaryCacheIsStaggeredAndExpiresAfterOneTick() {
        var center = new Vec3d(0, 0, 30);
        var hit = SecondaryAim.predict(BOW.projectile(), center, Vec3d.ZERO);
        var saved = new SecondaryAim.Estimate(BOW, Vec3d.ZERO, hit, 4);
        var reused = saved.reuse(5, 0, center.add(0.1, 0, 0), Vec3d.ZERO, BOW);
        assertNotNull(reused);
        assertTrue(reused.direction().x > 0);
        assertFalse(clear(BOW.projectile(), reused.ticks(), (from, to) -> false).test(reused.direction()));
        assertNull(saved.reuse(5, 1, center, Vec3d.ZERO, BOW));
        assertNull(saved.reuse(7, 0, center, Vec3d.ZERO, BOW));
        assertNull(saved.reuse(5, 0, center.add(5, 0, 0), Vec3d.ZERO, BOW));
        assertNull(saved.reuse(5, 0, center.add(0, 0, 0.3), Vec3d.ZERO, BOW));
        var crossbow = new RangedShot(RangedShot.Weapon.CROSSBOW, 0, 0, Vec3d.ZERO, Vec3d.ZERO);
        assertNull(saved.reuse(5, 0, center, Vec3d.ZERO, crossbow));
    }
}
