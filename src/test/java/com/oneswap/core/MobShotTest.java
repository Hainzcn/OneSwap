package com.oneswap.core;

import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.ProjectileForecast.Launch;
import com.oneswap.core.ProjectileForecast.Options;
import com.oneswap.core.ProjectileForecast.Prediction;
import com.oneswap.core.ProjectileForecast.Risk;
import com.oneswap.core.ProjectileForecast.Source;
import com.oneswap.core.ProjectileForecast.Terrain;
import com.oneswap.core.ThreatAwareness.Basis;
import com.oneswap.core.ThreatAwareness.Charge;
import com.oneswap.core.RangedShot.Weapon;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MobShotTest {
    private static final UUID SELF = new UUID(1, 1);
    private static final UUID SHOOTER = new UUID(2, 1);
    private static final Vec3d EYE = new Vec3d(0, 1.62, 0);
    private static final Vec3d LOOK = new Vec3d(0, 0, -1);
    private static final MobShot.Focus TARGET = new MobShot.Focus(Vec3d.ZERO, EYE, 1.8, Vec3d.ZERO, false);
    private static final Options DISPLAY = new Options(false, false, true, true, false, true);
    private static final Options WATCH = new Options(false, false, false, false, false, true);
    private static final Terrain OPEN = (from, to, t) -> null;

    private static PlayerPath player(double strafe) {
        var v = new Vec3d(strafe, 0, 0);
        return new PlayerPath(new PlayerPath.Frame(new Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3),
                EYE, v, v, true, true), (step, t) -> step, (box, step) -> step);
    }

    private static MobShot.Flight fire(Kind kind, double distance) {
        var feet = new Vec3d(0, 0, distance);
        return MobShot.flight(kind, feet, feet.add(EYE), 1.8, LOOK, TARGET);
    }

    private static Launch launch(Kind kind, double distance, Source source) {
        var shot = fire(kind, distance);
        var body = Box.of(shot.origin().add(0, 0.125, 0), 0.25, 0.25, 0.25);
        return new Launch(42, SHOOTER, kind, source, shot.origin(), shot.velocity(), 0, Set.of(SHOOTER),
                false, body, kind == Kind.FIREBALL || kind == Kind.SMALL_FIREBALL ? 0.1 : 0);
    }

    private static Prediction solve(Launch launch, PlayerPath player, Terrain terrain, Options options) {
        return ProjectileForecast.solve(launch, List.of(), SELF, player, terrain, options);
    }

    @Test
    void skeletonCrossbowAndDrownedShareTheMobCenterShotInsteadOfPlayerVelocity() {
        for (var kind : List.of(Kind.ARROW, Kind.TRIDENT)) {
            var shot = fire(kind, 9);
            assertEquals(1.52, shot.origin().y, 1e-6);
            var expected = new Vec3d(0, 0.6 - shot.origin().y + 9 * 0.2F, -9).normalize().multiply(1.6F);
            assertEquals(0, expected.distanceTo(shot.velocity()), 1e-7);
            var result = solve(launch(kind, 9, Source.UNKNOWN), player(0), OPEN, DISPLAY);
            assertEquals(Risk.DIRECT, result.risk());
            assertEquals(shot.origin().add(shot.velocity()), result.path().get(1));
            assertEquals(0, result.path().get(2).subtract(result.path().get(1))
                    .distanceTo(ArrowBallistics.nextVelocity(shot.velocity())), 1e-7);
            assertFalse(result.credible());
            assertTrue(IncomingAim.from(null, result).intersects());
        }
    }

    @Test
    void fireballsStartAtTheirOwnMuzzlesAndAccelerateBeforeEachCollision() {
        for (var kind : List.of(Kind.SMALL_FIREBALL, Kind.FIREBALL)) {
            var shot = fire(kind, 32);
            assertEquals(kind == Kind.FIREBALL ? 28 : 32, shot.origin().z);
            assertEquals(1.4, shot.origin().y, 1e-7);
            assertEquals(0.1, shot.velocity().length(), 1e-7);
            var result = solve(launch(kind, 32, Source.UNKNOWN), player(0), OPEN, DISPLAY);
            assertEquals(Risk.DIRECT, result.risk());
            assertEquals(0.2 * 0.95F, result.path().getFirst().distanceTo(result.path().get(1)), 1e-7);
            assertEquals((0.2 * 0.95F + 0.1) * 0.95F, result.path().get(1).distanceTo(result.path().get(2)), 1e-7);
            assertEquals(0.15 * 0.95F, kind.step(shot.velocity(), 0.05).length(), 1e-7);
        }
        assertEquals(Risk.DIRECT, solve(launch(Kind.SMALL_FIREBALL, 48, Source.UNKNOWN),
                player(0), OPEN, WATCH).risk());
        var far = solve(launch(Kind.FIREBALL, 64, Source.HOSTILE), player(0), OPEN, DISPLAY);
        assertEquals(Risk.DIRECT, far.risk());
        assertTrue(far.time() > 36 && far.time() < 64);
        assertFalse(far.credible());
    }

    @Test
    void breezeUsesTheChargeHeightAndAdjustsAimForMountedTargets() {
        var shot = fire(Kind.BREEZE, 10);
        assertEquals(1.2, shot.origin().y, 1e-6);
        assertEquals(0.7, shot.velocity().length(), 1e-6);
        assertTrue(shot.velocity().y < 0);
        assertEquals(shot.velocity(), Kind.BREEZE.step(shot.velocity(), 0));
        var rider = new MobShot.Focus(Vec3d.ZERO, EYE, 1.8, Vec3d.ZERO, true);
        var feet = new Vec3d(0, 0, 10);
        assertTrue(MobShot.flight(Kind.BREEZE, feet, feet.add(EYE), 1.8, LOOK, rider).velocity().y > 0);
        var result = solve(launch(Kind.BREEZE, 10, Source.UNKNOWN), player(0), OPEN, DISPLAY);
        assertEquals(Risk.DIRECT, result.risk());
        assertFalse(result.credible());
    }

    @Test
    void potionLeadsHorizontalMotionAndAppliesGravityBeforeTheFirstMove() {
        var feet = new Vec3d(0, 0, 9);
        var target = new MobShot.Focus(Vec3d.ZERO, EYE, 1.8, new Vec3d(0.25, 1, -0.2), false);
        var shot = MobShot.flight(Kind.POTION, feet, feet.add(EYE), 1.8, LOOK, target);
        var delta = new Vec3d(0.25, 1.62 - 1.1F, -9.2);
        assertEquals(0, delta.add(0, delta.horizontalLength() * 0.2, 0).normalize().multiply(0.75)
                .distanceTo(shot.velocity()), 1e-7);
        var launch = launch(Kind.POTION, 9, Source.HOSTILE);
        var result = solve(launch, player(0), OPEN, DISPLAY);
        assertEquals(launch.origin().add(launch.velocity().add(0, -0.05, 0).multiply(0.99F)), result.path().get(1));
        assertFalse(result.credible());
    }

    @Test
    void potionSplashUsesBoxDistanceAndVerticalBounds() {
        var potion = launch(Kind.POTION, 9, Source.HOSTILE);
        for (var point : List.of(new Vec3d(4.2, 1, 0), new Vec3d(4.6, 1, 0), new Vec3d(0, 4, 0))) {
            Terrain hit = (a, b, t) -> new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null, point, 0.5, Direction.UP);
            var result = solve(potion, player(0), hit, DISPLAY);
            assertEquals(point.x == 4.2 ? Risk.BLAST : Risk.NONE, result.risk());
            var preview = IncomingAim.from(null, result);
            assertEquals(point.x == 4.2, preview != null);
            if (preview != null) assertFalse(preview.intersects());
            assertFalse(result.credible());
        }
    }

    @Test
    void aShooterBehindCoverCanArcOverItButMayNotShootThroughIt() {
        var arrow = launch(Kind.ARROW, 10, Source.UNKNOWN);
        for (double height : new double[]{1.7, 2.5}) {
            var cover = new Box(-1, 0, 4.5, 1, height, 5.5);
            assertTrue(cover.raycast(EYE, arrow.origin()).isPresent());
            var hidden = new Terrain() {
                public ProjectilePath.Hit block(Vec3d a, Vec3d b, int tick) {
                    return cover.raycast(a, b).map(p -> new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null,
                            p, tick + a.distanceTo(p) / a.distanceTo(b), Direction.SOUTH)).orElse(null);
                }
                public boolean clear(Vec3d a, Vec3d b) { return false; }
            };
            var result = solve(arrow, player(0), hidden, DISPLAY);
            boolean over = height < 2;
            assertEquals(over, result.aimedAtSelf());
            assertEquals(over, result.risk() == Risk.DIRECT);
            var preview = IncomingAim.from(null, result);
            if (over) assertTrue(preview.intersects());
            else assertNull(preview);
            assertEquals(result.impact(), result.path().getLast());
            assertFalse(result.showsImpact());
            assertFalse(result.credible());
            if (!over) assertEquals(5.5, result.impact().z);
        }
    }

    @Test
    void aPointBlankShotCanBeIdentifiedBeforeItDisappearsButNotThroughCover() {
        var near = launch(Kind.ARROW, 1.5, Source.UNKNOWN);
        var target = player(0).at(0).body();
        assertTrue(ProjectileForecast.firstStepReaches(near, target));
        assertFalse(ProjectileForecast.firstStepReaches(launch(Kind.ARROW, 3, Source.UNKNOWN), target));
        assertFalse(ProjectileForecast.firstStepReaches(near, target.offset(1, 0, 0)));
        var impact = solve(near, player(0), OPEN, WATCH);
        assertTrue(impact.aimedAtSelf());
        assertTrue(impact.time() < 1);
        assertFalse(impact.credible());
        Terrain wall = (a, b, t) -> new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null, a.lerp(b, 0.3),
                t + 0.3, Direction.SOUTH);
        assertFalse(solve(near, player(0), wall, WATCH).threatensSelf());
    }

    @Test
    void aimedAtTheCurrentBodyButDodgedDoesNotBecomeAnAutomaticDefenseInput() {
        var arrow = launch(Kind.ARROW, 9, Source.HOSTILE);
        var missed = solve(arrow, player(0.6), OPEN, WATCH);
        assertTrue(missed.aimedAtSelf());
        assertTrue(missed.path().isEmpty());
        assertEquals(Risk.NONE, missed.risk());
        assertFalse(missed.credible());
        var preview = IncomingAim.from(null, solve(arrow, player(0.6), OPEN, DISPLAY));
        assertNotNull(preview);
        assertFalse(preview.intersects());
        assertTrue(solve(arrow, player(0), OPEN, WATCH).credible());
        var front = new ProjectilePath.Body(new UUID(4, 4), new Box(-1, 0, 5, 1, 3, 6), Vec3d.ZERO, null);
        assertFalse(ProjectileForecast.solve(arrow, List.of(front), SELF, player(0), OPEN, WATCH).threatensSelf());
        var intercepted = ProjectileForecast.solve(arrow, List.of(front), SELF, player(0), OPEN, DISPLAY);
        assertFalse(intercepted.threatensSelf());
        assertNull(IncomingAim.from(null, intercepted));
    }

    @Test
    void aReleaseSuppressesOnlyItsOwnRecoveryAndWitchNeedsObservedCadence() {
        assertFalse(MobShot.nextShot(Kind.POTION, Integer.MAX_VALUE));
        assertFalse(MobShot.nextShot(Kind.POTION, 44));
        assertTrue(MobShot.nextShot(Kind.POTION, 45));
        assertTrue(MobShot.nextShot(Kind.POTION, 60));
        assertFalse(MobShot.nextShot(Kind.POTION, 63));
        assertFalse(MobShot.nextShot(Kind.TRIDENT, 24));
        assertTrue(MobShot.nextShot(Kind.TRIDENT, 25));
        assertFalse(MobShot.nextShot(Kind.BREEZE, 4));
        assertTrue(MobShot.nextShot(Kind.BREEZE, 5));
        assertFalse(MobShot.nextShot(Kind.SMALL_FIREBALL, 2));
        assertTrue(MobShot.nextShot(Kind.SMALL_FIREBALL, 3));
    }

    @Test
    void onlyGhastsIgnorePitchAndEveryWeaponKeepsItsOwnRange() {
        for (var kind : List.of(Kind.ARROW, Kind.TRIDENT, Kind.BREEZE, Kind.POTION, Kind.SMALL_FIREBALL, Kind.FIREBALL)) {
            double limit = switch (kind) {
                case FIREBALL -> 64;
                case SMALL_FIREBALL -> 48;
                case BREEZE -> 24;
                case POTION -> 10;
                default -> 20;
            };
            assertTrue(MobShot.inRange(kind, 0, 0, 0, -limit));
            assertFalse(MobShot.inRange(kind, 0, 0, 0, -limit - 0.001));
            assertTrue(MobShot.inRange(kind, -45, 0, 6, -6));
            assertTrue(MobShot.inRange(kind, 315, 0, 6, -6));
            assertTrue(MobShot.inRange(kind, 45, 0, -6, -6));
            assertEquals(kind == Kind.FIREBALL, MobShot.inRange(kind, 0, 0, 6, -6));
        }
    }

    @Test
    void idleMobsAreStaggeredAndOnlyContinuousCandidatesGetEveryTick() {
        var history = new ShotHistory();
        var shooter = new ShotHistory.Key(SHOOTER, 4, Kind.ARROW, false);
        for (int t = 0; t < 4; t++) {
            int samples = 0;
            for (int i = 0; i < 400; i++) {
                if (history.sampleMob(new UUID(0, i), i, t)) samples++;
            }
            assertEquals(100, samples);
        }
        for (int t = 4; t <= 14; t++) {
            history.begin(t, true, false, key -> true);
            assertTrue(history.sampleMob(SHOOTER, 4, t));
            assertEquals(t >= 6, history.focused(shooter, null, t, 0, 0, 12));
        }
        assertFalse(history.focused(shooter, null, 15, 0, 0, -12));
        assertFalse(history.sampleMob(SHOOTER, 4, 17));
        assertFalse(history.focused(shooter, null, 20, 0, 0, 12));
        history.begin(22, true, false, key -> true);
        assertFalse(history.sampleMob(SHOOTER, 4, 22));
    }

    @Test
    void mobDwellUsesTheSameDynamicSectorAndRejectsAShortSweep() {
        var history = new ShotHistory();
        var ghast = new ShotHistory.Key(SHOOTER, 2, Kind.FIREBALL, false);
        for (int t = 0; t < 20; t++) assertFalse(history.focused(ghast, null, t, 2, 0, 64));
        for (int t = 28; t < 30; t++) assertFalse(history.focused(ghast, null, t, 1, 0, 64));
        assertFalse(history.focused(ghast, null, 30, 2, 0, 64));
        for (int t = 31; t <= 41; t++) assertEquals(t >= 33, history.focused(ghast, null, t, 1, 0, 64));
        assertTrue(history.focused(ghast, null, 42, 2, 0, 64));
        assertFalse(history.focused(ghast, null, 43, 2.2f, 0, 64));
    }

    @Test
    void blazeBurstKeepsFocusButStillRequiresTheShotInterval() {
        var history = new ShotHistory();
        var blaze = new ShotHistory.Key(SHOOTER, 2, Kind.SMALL_FIREBALL, false);
        for (int t = 0; t <= 10; t++) assertEquals(t >= 2, history.focused(blaze, null, t, 0, 0, 18));
        history.release(blaze, UUID.randomUUID(), EYE, LOOK, 10);
        for (int t = 11; t < 16; t++) {
            assertTrue(history.focused(blaze, null, t, 0, 0, 18));
            assertEquals(t >= 13, history.ready(blaze, t));
        }
        assertFalse(history.focused(blaze, null, 17, 0, 0, 18));
    }
    private Charge observe(ShotHistory history, MobShot.Action action, int tick) {
        var key = new ShotHistory.Key(SHOOTER, 2, action.kind(), false);
        return history.observeMob(key, action, tick, 0, 0, 10);
    }

    private MobShot.Action arrow(Weapon weapon, Hand hand, int ticks, boolean loaded) {
        return new MobShot.Action(Kind.ARROW, new RangedShot.Held(weapon, hand, ticks),
                weapon == Weapon.BOW ? 20 : 15, loaded);
    }

    @Test
    void lateSamplesPreserveObservedDrawAndLoadingCompletionDoesNotLoop() {
        var history = new ShotHistory();
        for (int t = 0; t < 75; t++) {
            var charge = observe(history, arrow(Weapon.BOW, Hand.MAIN_HAND, 8 + t, false), t);
            if (t < 2) assertNull(charge);
            else assertEquals(Math.min(1, (8 + t) / 20f), charge.to());
        }
        assertNull(observe(history, arrow(Weapon.BOW, Hand.MAIN_HAND, 1, false), 75));
        for (int t = 76; t < 130; t++) {
            boolean loaded = t >= 91;
            var draw = arrow(Weapon.CROSSBOW, Hand.MAIN_HAND, loaded ? 0 : t - 76, loaded);
            var charge = observe(history, draw, t);
            if (t < 78) assertNull(charge);
            else assertEquals(Math.min(1, (t - 76) / 15f), charge.to());
        }
        assertNull(observe(history, arrow(Weapon.CROSSBOW, Hand.OFF_HAND, 0, true), 130));
        assertNull(observe(history, arrow(Weapon.CROSSBOW, Hand.MAIN_HAND, 0, false), 131));
    }

    @Test
    void everyFireballStartsAFreshIntervalUntilTheThirdEndsTheVolley() {
        var history = new ShotHistory();
        var blaze = new ShotHistory.Key(SHOOTER, 2, Kind.SMALL_FIREBALL, false);
        var action = new MobShot.Action(Kind.SMALL_FIREBALL, null, 60, false);
        for (int t = 0; t <= 60; t++) {
            var charge = observe(history, action, t);
            if (t < 2) assertNull(charge);
            else {
                assertEquals(Basis.OBSERVED, charge.basis());
                assertEquals(t / 60f, charge.to());
            }
        }
        for (int t = 61; t <= 75; t++) {
            if (t % 6 == 1) {
                var projectile = UUID.randomUUID();
                history.release(blaze, projectile, EYE, LOOK, t);
                assertNull(history.release(blaze, projectile, EYE, LOOK, t + 1));
            }
            var charge = observe(history, action, t);
            if (t % 6 == 1 || t >= 73) assertNull(charge);
            else {
                assertEquals(Basis.INTERVAL, charge.basis());
                assertEquals((t - 1) % 6 / 6f, charge.to());
            }
        }
        assertNull(observe(history, action, 77));
        assertNull(observe(history, action, 78));
        assertEquals(2 / 60f, observe(history, action, 79).to());
    }

    @Test
    void shortActionsCancelWithoutCrossingRecoveryOrAChangeOfTarget() {
        var history = new ShotHistory();
        var ghast = new MobShot.Action(Kind.FIREBALL, null, 20, false);
        for (int t = 0; t < 9; t++) {
            var charge = observe(history, ghast, t);
            if (t < 2) assertNull(charge);
            else assertEquals((11 + t) / 20f, charge.to());
        }
        var breeze = new MobShot.Action(Kind.BREEZE, null, 15, false);
        var key = new ShotHistory.Key(SHOOTER, 2, Kind.BREEZE, false);
        assertNull(observe(history, breeze, 9));
        assertNull(observe(history, breeze, 10));
        assertEquals(2 / 15f, observe(history, breeze, 11).to());
        assertNull(history.observeMob(key, breeze, 12, 180, 0, 10));
        assertNull(observe(history, breeze, 13));
        for (int t = 14; t < 28; t++) observe(history, breeze, t);
        assertEquals(1, observe(history, breeze, 28).to());
        history.release(key, UUID.randomUUID(), EYE, LOOK, 29);
        for (int t = 29; t <= 33; t++) assertNull(observe(history, breeze, t));
    }

    @Test
    void continuousTridentUseNeedsARealThrowAndWitchNeedsARecentPotion() {
        var history = new ShotHistory();
        var trident = new MobShot.Action(Kind.TRIDENT, new RangedShot.Held(Weapon.TRIDENT, Hand.MAIN_HAND, 47), 40, false);
        for (int t = 0; t <= 10; t++) {
            assertEquals(t < 2 ? null : Charge.UNKNOWN, observe(history, trident, t));
        }
        history.release(new ShotHistory.Key(SHOOTER, 2, Kind.TRIDENT, false), UUID.randomUUID(), EYE, LOOK, 11);
        assertNull(observe(history, trident, 11));
        for (int t = 12; t <= 51; t++) {
            var charge = observe(history, trident, t);
            assertEquals(Basis.INTERVAL, charge.basis());
            assertEquals((t - 11) / 40f, charge.to());
        }
        assertEquals(Charge.UNKNOWN, observe(history, trident, 52));
        var witch = new MobShot.Action(Kind.POTION, null, 0, false);
        assertNull(observe(history, witch, 53));
        history.release(new ShotHistory.Key(SHOOTER, 2, Kind.POTION, false), UUID.randomUUID(), EYE, LOOK, 54);
        for (int t = 54; t <= 117; t++) {
            assertEquals(t >= 101 && t <= 116 ? Charge.UNKNOWN : null, observe(history, witch, t));
        }
        history.clear();
        assertNull(observe(history, witch, 108));
    }
}
