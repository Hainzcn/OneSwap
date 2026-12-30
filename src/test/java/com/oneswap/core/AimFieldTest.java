package com.oneswap.core;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;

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
        return new TargetTrack.Forecast(estimate, TargetTrack.predict(feet, velocity, 0, (v, p) -> v), 0.6, 1.8, false);
    }

    private AimField field(TargetTrack.Forecast target, boolean shield, BiPredicate<Vec3d, Vec3d> clear) {
        var shot = BOW.projectile().solve(target::center);
        assertNotNull(shot);
        return AimField.compute(BOW, target, shot, shield, clear);
    }

    @Test
    void unreliableLongShotsStayDimAndShieldReducesScore() {
        var stable = field(target(15, 0, 0), false, CLEAR);
        var distant = field(target(80, 0.23, 0.7), false, CLEAR);
        assertTrue(stable.peak() > 0.9);
        assertTrue(distant.peak() < 0.2);
        assertTrue(field(target(15, 0, 0), true, CLEAR).peak() <= 0.21);
        assertEquals(stable.peak(), stable.at(stable.recommendation()));
        assertEquals(0, stable.at(stable.axis().negate()));
        assertEquals(0, stable.at(stable.axis().add(1, 0, 0).normalize()));
        assertEquals(stable.axis().x, stable.recommendation().x, 1e-7);
    }

    @Test
    void occlusionClipsGridAndForcesPeakOntoOpenSide() {
        var enemy = target(20, 0, 0);
        assertEquals(0, field(enemy, false, (a, b) -> b.z < 8).peak());
        var calls = new AtomicInteger();
        var partial = field(enemy, false, (a, b) -> {
            calls.incrementAndGet();
            return b.z < 8 || b.x > 0.01;
        });
        assertTrue(partial.peak() > 0.25);
        assertTrue(partial.recommendation().x > 0);
        assertEquals(0, partial.at(partial.axis()));
        assertTrue(calls.get() <= 25 * 7);
        var open = field(enemy, false, CLEAR);
        assertFalse(partial.compatible(open));
        var original = preview(open, 3, 1, false);
        var changed = preview(partial, 3, 1, false);
        assertFalse(changed.blendsFrom(original));
        assertTrue(changed.tracksFrom(original));
        assertFalse(changed.tracksFrom(preview(open, 4, 1, false)));
        assertFalse(preview(open, 3, 1, true).tracksFrom(original));
    }

    private ArrowAim preview(AimField field, int id, double charge, boolean snap) {
        return new ArrowAim(id, new java.util.UUID(0, id), RangedShot.Weapon.BOW, charge, 6, field, snap, null,
                Vec3d.ZERO, List.of(), List.of());
    }

    private ArrowAim drawing(int ticks, double distance, BiPredicate<Vec3d, Vec3d> clear) {
        var bow = new RangedShot(RangedShot.Weapon.BOW, ticks, 0, new Vec3d(0, 0.62, 0), Vec3d.ZERO);
        var enemy = target(distance, 0, 0);
        var solution = bow.projectile().solve(enemy::center);
        if (solution == null) {
            return null;
        }
        var field = AimField.compute(bow, enemy, solution, false, clear);
        return new ArrowAim(3, new java.util.UUID(0, 3), bow.weapon(), bow.charge(), solution.ticks(), field, false,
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
                    double dot = old.field().recommendation().dotProduct(now.field().recommendation());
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
        assertFalse(edge.field().sameMask(early.field()));
        assertTrue(edge.blendsFrom(early));
        var blocked = drawing(10, 20, (a, b) -> b.z < 5 || b.x > 0.01);
        assertTrue(blocked.field().peak() > 0);
        assertEquals(0, blocked.field().at(blocked.field().axis()));
        assertFalse(blocked.blendsFrom(early));
        assertFalse(drawing(10, 5, CLEAR).blendsFrom(early));
        var trident = new RangedShot(RangedShot.Weapon.TRIDENT, 5, 0, Vec3d.ZERO, Vec3d.ZERO);
        assertNull(ArrowAim.nextDrawAxis(trident, target(20, 0, 0)));
    }

    @Test
    void recommendationRetainsIdentityAndUsesConnectedHighScores() {
        var bright = field(target(18, 0, 0), false, CLEAR);
        var distant = field(target(80, 0, 0), false, CLEAR);
        assertTrue(distant.radius() > 0 && distant.radius() < bright.radius());
        var partial = field(target(18, 0, 0), false, (a, b) -> b.z < 8 || b.x > 0.01);
        assertTrue(partial.radius() < bright.radius());
        for (var area : List.of(bright, distant, partial)) {
            for (int i = 0; i <= 40; i++) {
                Vec3d point = area.radiusRight().lerp(area.radiusUp(), i / 40.0);
                assertTrue(area.at(point.lerp(area.recommendation(), 0.01)) >= area.peak() * 0.85);
            }
        }
        var ready = preview(bright, 5, 1, false);
        assertTrue(ready.blendsFrom(preview(bright, 5, 1, false)));
        assertFalse(ready.blendsFrom(preview(bright, 7, 1, false)));
        assertFalse(preview(bright, 5, 1, true).blendsFrom(ready));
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

    @Test
    void futureAimIncludesIncreasingChargeTargetAndShooterMovement() {
        var target = target(18, 0.18, 0);
        var bow = new RangedShot(RangedShot.Weapon.BOW, 12, 0, Vec3d.ZERO, Vec3d.ZERO);
        var now = ArrowAim.delayed(bow, target, 0, CLEAR);
        assertNotNull(now);
        for (int i = 0; i < 10; i++) {
            bow = bow.next(Vec3d.ZERO);
        }
        var later = ArrowAim.delayed(bow, target, 10, CLEAR);
        assertNotNull(later);
        assertTrue(later.direction().y < now.direction().y);
        assertTrue(later.direction().x > now.direction().x);
        var moving = ArrowAim.delayed(bow.next(new Vec3d(0.12, 0, 0)), target, 10, CLEAR);
        assertNotNull(moving);
        assertTrue(moving.direction().x < later.direction().x);
        assertNull(ArrowAim.delayed(bow, target, 10, (a, b) -> b.z < 8));
    }

    @Test
    void differentWeaponsRespectDrawTimeCarryAndImpactDamage() {
        Vec3d velocity = new Vec3d(0.3, 0, 0);
        var trident = new RangedShot(RangedShot.Weapon.TRIDENT, 9, 0, Vec3d.ZERO, velocity);
        assertEquals(0, trident.projectile().speed());
        assertEquals(2.5, trident.next(velocity).projectile().speed());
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
        assertFalse(secondary.clear(BOW.projectile(), (a, b) -> false));
    }

    @Test
    void leadingKeepsFocusAndExtraPredictionsUseOnlyCenterPaths() {
        var enemy = target(30, 0.15, 0);
        var shot = BOW.projectile().solve(enemy::center);
        var rays = new AtomicInteger();
        var field = AimField.compute(BOW, enemy, shot, false, (a, b) -> {
            rays.incrementAndGet();
            return true;
        });
        assertTrue(rays.get() > 0 && rays.get() <= 25 * Math.ceil(shot.ticks()));
        var last = preview(field, 4, 1, false);
        var focus = new AimFocus();
        var held = new TargetScan.Candidate(last.target(), null, TargetScan.Kind.FRIEND, true, false, false,
                30, 32, true, false, false);
        var direct = new TargetScan.Candidate(last.target(), null, TargetScan.Kind.FRIEND, true, false, false,
                30, 0, true, true, false);
        var memory = new AttackMemory();
        var input = new AimFocus.Observation(Vec3d.ZERO, field.recommendation(), 1, java.util.Map.of(),
                ProjectilePath.Trace.EMPTY, last);
        focus.select(List.of(direct), null, input, memory, 0, java.util.Set.of(), 0);
        assertSame(held, focus.select(List.of(held), null, input, memory, 1, java.util.Set.of(), 0).main());
        var away = new AimFocus.Observation(Vec3d.ZERO, field.recommendation().negate(), 1, java.util.Map.of(),
                ProjectilePath.Trace.EMPTY, last);
        assertNull(focus.select(List.of(held), null, away, memory, 2, java.util.Set.of(), 0).main());
        for (int count : new int[] {0, 3, 7}) {
            var calls = new AtomicInteger();
            for (int i = 0; i < count; i++) {
                var result = SecondaryAim.predict(BOW.projectile(), enemy.center(0), enemy.estimate().velocity());
                assertTrue(result.clear(BOW.projectile(), (a, b) -> { calls.incrementAndGet(); return true; }));
            }
            assertEquals(count * Math.ceil(shot.ticks()), calls.get());
            System.out.printf("targets=%d primarySegments=%d secondarySegments=%d%n",
                    count + 1, rays.get(), calls.get());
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
        assertFalse(reused.clear(BOW.projectile(), (from, to) -> false));
        assertNull(saved.reuse(5, 1, center, Vec3d.ZERO, BOW));
        assertNull(saved.reuse(7, 0, center, Vec3d.ZERO, BOW));
        assertNull(saved.reuse(5, 0, center.add(5, 0, 0), Vec3d.ZERO, BOW));
        assertNull(saved.reuse(5, 0, center.add(0, 0, 0.3), Vec3d.ZERO, BOW));
        var crossbow = new RangedShot(RangedShot.Weapon.CROSSBOW, 0, 0, Vec3d.ZERO, Vec3d.ZERO);
        assertNull(saved.reuse(5, 0, center, Vec3d.ZERO, crossbow));
    }
}
