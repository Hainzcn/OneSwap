package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.RangedShot.Held;
import com.oneswap.core.RangedShot.Weapon;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ChargedProjectilesComponent;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.potion.Potions;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class IncomingAimTest {
    private static final UUID SELF = new UUID(1, 1);
    private static final UUID SHOOTER = new UUID(2, 2);
    private static final Vec3d EYE = new Vec3d(0, 1.52, 9);
    private static final Vec3d LOOK = new Vec3d(0, 0, -1);
    private static final Held BOW = new Held(Weapon.BOW, Hand.MAIN_HAND, 20);
    private static final ShotHistory.Key ARCHER = new ShotHistory.Key(SHOOTER, 1, Kind.ARROW, true);

    @BeforeAll
    static void registries() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    @Test
    void onlyHarmfulSplashContentsAreThreats() {
        for (var potion : List.of(Potions.POISON, Potions.HARMING, Potions.SLOWNESS, Potions.WEAKNESS)) {
            assertTrue(ProjectileForecast.harmful(new PotionContentsComponent(potion)));
        }
        for (var potion : List.of(Potions.WATER, Potions.HEALING, Potions.REGENERATION)) {
            assertFalse(ProjectileForecast.harmful(new PotionContentsComponent(potion)));
        }
        assertFalse(ProjectileForecast.harmful(PotionContentsComponent.DEFAULT));
    }

    private static boolean aim(ShotHistory history, int tick, float yaw, double offset, double distance) {
        double angle = Math.toRadians(yaw + offset);
        var held = new Held(Weapon.BOW, Hand.MAIN_HAND, tick);
        return history.focused(ARCHER, held, tick, yaw, -Math.sin(angle) * distance, Math.cos(angle) * distance);
    }

    @Test
    void entryAndExitNarrowWithDistanceOnBothSidesOfAnyHeading() {
        for (float yaw : new float[]{-359, -180, -91, -1, 0, 45, 90, 179, 270, 725}) {
            for (double distance : new double[]{0.3, 2, 10, 11.5, 16, 32, 64, 96}) {
                double enter = Math.min(10, Math.toDegrees(Math.asin(Math.min(1, 2 / distance))));
                double exit = Math.min(12, Math.toDegrees(Math.asin(Math.min(1, 2.4 / distance))));
                for (int side : new int[]{-1, 1}) {
                    var history = new ShotHistory();
                    for (int t = 0; t < 12; t++) assertFalse(aim(history, t, yaw, side * (enter + 0.001), distance));
                    for (int t = 12; t < 22; t++) assertFalse(aim(history, t, yaw, side * enter, distance));
                    assertTrue(aim(history, 22, yaw, side * enter, distance));
                    assertTrue(aim(history, 23, yaw, side * exit, distance));
                    assertFalse(aim(history, 24, yaw, side * (exit + 0.001), distance));
                    for (int t = 25; t < 38; t++) assertFalse(aim(history, t, yaw, side * exit, distance));
                }
            }
        }
    }

    @Test
    void aSweepOrDriftIntoTheExitBandCannotAccumulateAWarning() {
        var history = new ShotHistory();
        for (int t = 0; t < 20; t++) assertFalse(aim(history, t, 0, -30 + t * 3, 8));
        for (int t = 20; t < 40; t++) assertFalse(aim(history, t, 0, t % 10 == 9 ? 11 : 0, 8));
        for (int t = 40; t < 50; t++) assertFalse(aim(history, t, 0, 1, 8));
        assertTrue(aim(history, 50, 0, 1, 8));
        assertTrue(aim(history, 51, 0, 11, 8));
        assertFalse(aim(history, 52, 0, 11, 32));
        for (int t = 53; t < 63; t++) assertFalse(aim(history, t, 0, 1, 32));
        assertTrue(aim(history, 63, 0, 1, 32));
    }

    @Test
    void minecraftHeadYawWrapsAndRequiresANonzeroForwardDirection() {
        var history = new ShotHistory();
        for (int tick = 0; tick <= 10; tick++) {
            assertEquals(tick == 10, history.focused(ARCHER, BOW, tick, tick % 2 == 0 ? 359 : 1, 0, 10));
        }
        assertTrue(history.focused(ARCHER, BOW, 11, 90, -10, 0));
        assertTrue(history.focused(ARCHER, BOW, 12, -90, 10, 0));
        assertTrue(history.focused(ARCHER, BOW, 13, 180, 0, -10));
        assertFalse(history.focused(ARCHER, BOW, 14, 180, 0, 0));
        for (int tick = 15; tick <= 30; tick++) assertFalse(history.focused(ARCHER, BOW, tick, 0, 0, -10));
        for (int tick = 31; tick <= 45; tick++) assertFalse(history.focused(ARCHER, BOW, tick, Float.NaN, 0, 10));
    }

    @Test
    void loadedCrossbowsAndChargingTridentsAlsoWaitForSustainedAim() {
        for (var weapon : List.of(Weapon.CROSSBOW, Weapon.TRIDENT)) {
            var history = new ShotHistory();
            var key = new ShotHistory.Key(SHOOTER, 1, weapon == Weapon.TRIDENT ? Kind.TRIDENT : Kind.ARROW, true);
            for (int tick = 0; tick <= 22; tick++) {
                var held = new Held(weapon, Hand.OFF_HAND, weapon == Weapon.CROSSBOW ? 0 : tick);
                float yaw = tick < 12 ? 6 : 1;
                assertEquals(tick == 22, history.focused(key, held, tick, yaw, 0, 32));
            }
        }
    }

    private static ShotHistory confirmed() {
        var history = new ShotHistory();
        for (int t = 0; t <= 10; t++) assertEquals(t == 10, history.focused(ARCHER, BOW, t, 0, 0, 10));
        return history;
    }

    @Test
    void eitherConsumerKeepsObservationButOnlyAwarenessKeepsAttackEvidence() {
        for (int mask = 0; mask < 16; mask++) {
            var cfg = com.oneswap.config.OneSwapConfig.defaults();
            cfg.threatAwareness = (mask & 1) != 0;
            cfg.incomingAim = (mask & 2) != 0;
            cfg.targetHealth = (mask & 4) != 0;
            cfg.redThroughWalls = (mask & 8) != 0;
            var history = confirmed();
            history.prepare(ARCHER, EYE, LOOK, 10);
            boolean active = history.begin(11, ProjectileForecast.options(cfg, true).sense(), cfg.incomingAim, key -> true);
            assertEquals((mask & 3) != 0, active);
            assertEquals(active, history.focused(ARCHER, BOW, 11, 0, 0, 10));
            assertEquals(cfg.threatAwareness, history.release(ARCHER, UUID.randomUUID(), EYE, LOOK, 11).matched());
        }
        var history = confirmed();
        history.prepare(ARCHER, EYE, LOOK, 10);
        history.begin(11, true, true, key -> false);
        assertFalse(history.focused(ARCHER, BOW, 11, 0, 0, 10));
        assertFalse(history.release(ARCHER, UUID.randomUUID(), EYE, LOOK, 11).matched());
    }

    @Test
    void unloadAndReloadBetweenTicksCannotReuseTheSameIdentity() {
        var history = confirmed();
        history.prepare(ARCHER, EYE, LOOK, 10);
        var witch = new ShotHistory.Key(SHOOTER, 1, Kind.POTION, false);
        history.release(witch, UUID.randomUUID(), EYE, LOOK, 10);
        assertTrue(history.ready(witch, 55));
        history.forget(SHOOTER);
        assertFalse(history.ready(witch, 55));
        assertFalse(history.focused(ARCHER, BOW, 11, 0, 0, 10));
        assertFalse(history.release(ARCHER, UUID.randomUUID(), EYE, LOOK, 11).matched());
    }

    @Test
    void dwellRequiresTheSameIdentityWeaponHandAndUninterruptedCharge() {
        var sameId = new ShotHistory.Key(SELF, ARCHER.id(), Kind.ARROW, true);
        var respawn = new ShotHistory.Key(SHOOTER, 2, Kind.ARROW, true);
        var spear = new ShotHistory.Key(SHOOTER, 1, Kind.TRIDENT, true);
        assertFalse(confirmed().focused(sameId, BOW, 11, 0, 0, 10));
        assertFalse(confirmed().focused(respawn, BOW, 11, 0, 0, 10));
        for (var next : List.of(new Held(Weapon.BOW, Hand.OFF_HAND, 21), new Held(Weapon.BOW, Hand.MAIN_HAND, 1),
                new Held(Weapon.CROSSBOW, Hand.MAIN_HAND, 0), new Held(Weapon.TRIDENT, Hand.MAIN_HAND, 21))) {
            var key = next.weapon() == Weapon.TRIDENT ? spear : ARCHER;
            assertFalse(confirmed().focused(key, next, 11, 0, 0, 10));
        }
        assertFalse(confirmed().focused(ARCHER, BOW, 12, 0, 0, 10));
        var history = confirmed();
        history.release(ARCHER, UUID.randomUUID(), EYE, LOOK, 10);
        assertFalse(history.focused(ARCHER, BOW, 11, 0, 0, 10));
        history = confirmed();
        history.clear();
        assertFalse(history.focused(ARCHER, BOW, 11, 0, 0, 10));
    }

    private static int admitted(double distance) {
        var history = new ShotHistory();
        int count = 0;
        for (int heading = 0; heading < 360; heading++) {
            var bow = new ShotHistory.Key(new UUID(3, heading), heading, Kind.ARROW, true);
            for (int t = 0; t <= 10; t++) {
                if (history.focused(bow, BOW, t, heading + 0.5f, 0, distance)) {
                    assertEquals(10, t);
                    count++;
                }
            }
        }
        return count;
    }

    @Test
    void onlyTheSustainedSectorOfAUniformCircleReachesBallistics() {
        assertEquals(20, admitted(10));
        assertEquals(8, admitted(32));
        assertEquals(4, admitted(64));
        assertEquals(2, admitted(96));
    }

    @Test
    void chargeAndShooterVelocityMatchTheLocalBallistics() {
        var carry = new Vec3d(0.2, -0.1, 0.3);
        assertEquals(0, new RangedShot(Weapon.BOW, 2, 0, EYE, carry).projectile().speed());
        var partial = new RangedShot(Weapon.BOW, 10, 0, EYE, carry).projectile();
        assertEquals(1.25, partial.speed(), 1e-6);
        assertEquals(0, partial.initialVelocity(LOOK).distanceTo(carry.add(0, 0, -1.25)), 1e-6);
        assertEquals(0, new RangedShot(Weapon.TRIDENT, 9, 0, EYE, carry).projectile().speed());
        var thrown = new RangedShot(Weapon.TRIDENT, 10, 0, EYE, carry).projectile();
        assertEquals(carry.add(0, 0, -2.5), thrown.initialVelocity(LOOK));
        var crossbow = new RangedShot(Weapon.CROSSBOW, 0, 0, EYE, carry).projectile();
        assertEquals(0, crossbow.initialVelocity(LOOK).distanceTo(LOOK.multiply(3.15)), 1e-6);
    }

    @Test
    void loadedCrossbowsAcceptArrowsAndExcludeFireworks() {
        var crossbow = new ItemStack(Items.CROSSBOW);
        assertFalse(RangedShot.loadedArrow(crossbow));
        for (var ammo : List.of(Items.ARROW, Items.TIPPED_ARROW, Items.SPECTRAL_ARROW)) {
            crossbow.set(DataComponentTypes.CHARGED_PROJECTILES, ChargedProjectilesComponent.of(new ItemStack(ammo)));
            assertTrue(RangedShot.loadedArrow(crossbow));
        }
        crossbow.set(DataComponentTypes.CHARGED_PROJECTILES,
                ChargedProjectilesComponent.of(new ItemStack(Items.FIREWORK_ROCKET)));
        assertFalse(RangedShot.loadedArrow(crossbow));
        assertFalse(RangedShot.loadedArrow(new ItemStack(Items.BOW)));
    }

    private IncomingAim trace(Held held, List<ProjectilePath.Body> bodies, ProjectileForecast.Terrain terrain) {
        var frame = new PlayerPath.Frame(new Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3),
                new Vec3d(0, 1.62, 0), Vec3d.ZERO, Vec3d.ZERO, true, true);
        var player = new PlayerPath(frame, (v, t) -> v, (body, step) -> step);
        var arrow = new RangedShot(held.weapon(), held.ticks(), 0, EYE, Vec3d.ZERO).projectile();
        var launch = new ProjectileForecast.Launch(15, SHOOTER, IncomingAim.kind(held), ProjectileForecast.Source.UNKNOWN,
                EYE, arrow.initialVelocity(LOOK), 0, Set.of(SHOOTER), false, Box.of(EYE, 0.5, 0.5, 0.5), 0);
        var result = ProjectileForecast.solve(launch, bodies, SELF, player, terrain,
                new ProjectileForecast.Options(false, false, true, false, false, false));
        assertFalse(result.credible());
        return IncomingAim.from(held, result);
    }

    @Test
    void preReleaseFirstContactIsDisplayOnly() {
        var shooter = new ProjectilePath.Body(SHOOTER, Box.of(EYE, 0.6, 1.8, 0.6), Vec3d.ZERO, null);
        var front = new ProjectilePath.Body(new UUID(3, 3), Box.of(EYE.add(0, 0, -4), 0.6, 1.8, 0.6), Vec3d.ZERO, null);
        ProjectileForecast.Terrain open = (from, to, tick) -> null;
        for (var held : List.of(BOW, new Held(Weapon.CROSSBOW, Hand.OFF_HAND, 0),
                new Held(Weapon.TRIDENT, Hand.MAIN_HAND, 10))) {
            var direct = trace(held, List.of(shooter), open);
            assertTrue(direct.intersects());
            var observation = new ProjectileForecast.Observation(List.of(), Map.of(SHOOTER, direct));
            assertTrue(observation.projectiles().isEmpty());
            assertFalse(trace(held, List.of(shooter, front), open).intersects());
            var wall = trace(held, List.of(shooter), (from, to, tick) ->
                    new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null, from.lerp(to, 0.5), tick + 0.5));
            assertFalse(wall.intersects());
            assertEquals(2, wall.path().size());
            assertNull(trace(held, List.of(shooter), (from, to, tick) ->
                    new ProjectilePath.Hit(ProjectilePath.Type.UNKNOWN, null, from, tick)));
        }
        var cfg = OneSwapConfig.defaults();
        cfg.threatAwareness = false;
        cfg.incomingAim = true;
        assertFalse(ProjectileForecast.options(cfg, true).active());
    }

    @Test
    void temporaryOcclusionDoesNotCutOffThePathOrHideDirectHits() {
        var partlyHidden = new ProjectileForecast.Terrain() {
            public ProjectilePath.Hit block(Vec3d from, Vec3d to, int tick) { return null; }
            public boolean clear(Vec3d from, Vec3d to) { return to.z < 1; }
        };
        for (var held : List.of(BOW, new Held(Weapon.CROSSBOW, Hand.OFF_HAND, 0),
                new Held(Weapon.TRIDENT, Hand.MAIN_HAND, 10))) {
            var open = trace(held, List.of(), (from, to, tick) -> null);
            var result = trace(held, List.of(), partlyHidden);
            assertTrue(result.intersects());
            assertEquals(open.path(), result.path());
            assertEquals(EYE, result.path().getFirst());
            assertTrue(result.path().size() >= 4);
            assertTrue(result.path().getLast().z >= 0.3 && result.path().getLast().z < 1);
        }
    }

    @Test
    void releaseHandoffIsSpecificToShooterAndAmmunition() {
        var history = new ShotHistory();
        var bow = new ShotHistory.Key(SHOOTER, 1, IncomingAim.kind(BOW), true);
        assertTrue(history.ready(bow, 30));
        assertFalse(history.release(bow, UUID.randomUUID(), EYE, LOOK, 30).matched());
        assertFalse(history.ready(bow, 32));
        assertTrue(history.ready(bow, 33));
        assertTrue(history.ready(new ShotHistory.Key(SHOOTER, 1, Kind.TRIDENT, true), 30));
        assertTrue(history.ready(new ShotHistory.Key(SELF, 1, Kind.ARROW, true), 30));
        assertTrue(history.ready(new ShotHistory.Key(SHOOTER, 2, Kind.ARROW, true), 30));
        var witch = new ShotHistory.Key(SHOOTER, 3, Kind.POTION, false);
        assertFalse(history.ready(witch, 29));
        assertFalse(history.release(witch, UUID.randomUUID(), EYE, LOOK, 30).matched());
        assertFalse(history.ready(witch, 74));
        assertTrue(history.ready(witch, 75));
        history.begin(93, true, false, key -> true);
        assertFalse(history.ready(witch, 93));
        history.clear();
        assertTrue(history.ready(bow, 30));
    }

    @Test
    void spreadCanMissAfterAConfirmedAimButOnlyAnActualMatchingReleaseCounts() {
        var book = new ShotHistory();
        var mob = new ShotHistory.Key(SHOOTER, 1, Kind.ARROW, false);
        var player = new ShotHistory.Key(SELF, 2, Kind.ARROW, true);
        var drift = LOOK.rotateY((float) Math.toRadians(7));
        book.prepare(mob, EYE, LOOK, 5);
        book.prepare(player, EYE, LOOK, 5);
        assertTrue(book.release(mob, UUID.randomUUID(), EYE, drift, 7).matched());
        assertTrue(book.release(mob, UUID.randomUUID(), EYE, drift, 7).matched());
        assertFalse(book.release(player, UUID.randomUUID(), EYE, drift, 7).matched());
        book.prepare(mob, EYE, LOOK, 10);
        assertFalse(book.release(mob, UUID.randomUUID(), EYE.add(0, 0, 3), LOOK, 11).matched());
        book.prepare(mob, EYE, LOOK, 14);
        assertFalse(book.release(mob, UUID.randomUUID(), EYE, LOOK.negate(), 14).matched());
        book.prepare(mob, EYE, LOOK, 20);
        assertFalse(book.release(mob, UUID.randomUUID(), EYE, LOOK, 23).matched());
        book.prepare(player, EYE, LOOK, 30);
        assertTrue(book.release(player, UUID.randomUUID(), EYE, LOOK, 31).matched());
    }

    @Test
    void handSwitchRestartOrSharpTurnBreaksInterpolation() {
        assertTrue(BOW.continues(new Held(Weapon.BOW, Hand.MAIN_HAND, 19)));
        assertFalse(BOW.continues(null));
        assertFalse(BOW.continues(new Held(Weapon.BOW, Hand.OFF_HAND, 19)));
        assertFalse(BOW.continues(new Held(Weapon.TRIDENT, Hand.MAIN_HAND, 19)));
        assertFalse(new Held(Weapon.BOW, Hand.MAIN_HAND, 3).continues(BOW));
        var path = List.of(EYE, EYE.add(LOOK));
        var aim = new IncomingAim(1, SHOOTER, Kind.ARROW, BOW, LOOK, path, false);
        assertTrue(aim.continues(aim));
        assertFalse(aim.continues(new IncomingAim(1, SHOOTER, Kind.ARROW, BOW, LOOK, path, true)));
        assertFalse(aim.continues(new IncomingAim(1, SHOOTER, Kind.ARROW, BOW, LOOK.negate(), path, false)));
        assertFalse(aim.continues(new IncomingAim(1, SELF, Kind.ARROW, BOW, LOOK, path, false)));
        assertFalse(aim.continues(new IncomingAim(2, SHOOTER, Kind.ARROW, BOW, LOOK, path, false)));
        assertFalse(aim.continues(new IncomingAim(1, SHOOTER, Kind.ARROW, BOW, LOOK, List.of(Vec3d.ZERO), false)));
    }
}
