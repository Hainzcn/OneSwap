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
        assertFalse(preview(partial, 3, 1, false, false).blendsFrom(preview(open, 3, 1, false, false)));
    }

    private ArrowAim preview(AimField field, int id, double charge, boolean blocked, boolean snap) {
        return new ArrowAim(id, RangedShot.Weapon.BOW, charge, 6, field, snap, blocked,
                List.of(), List.of(), List.of());
    }

    @Test
    void releaseRequiresChargeOpenPathAndStrongLocalScore() {
        var bright = field(target(18, 0, 0), false, CLEAR);
        var aim = bright.recommendation();
        var ready = preview(bright, 5, 1, false, false);
        assertEquals(ArrowAim.Cue.RELEASE, ready.cue(aim));
        assertEquals(ArrowAim.Cue.READY, ready.cue(aim.negate()));
        assertEquals(ArrowAim.Cue.DRAW, preview(bright, 5, 0.8, false, false).cue(aim));
        assertEquals(ArrowAim.Cue.BLOCKED, preview(bright, 5, 1, true, false).cue(aim));
        var dim = field(target(18, 0, 0), true, CLEAR);
        assertEquals(ArrowAim.Cue.UNCERTAIN, preview(dim, 5, 1, false, false).cue(dim.recommendation()));
        assertTrue(ready.blendsFrom(preview(bright, 5, 1, false, false)));
        assertFalse(ready.blendsFrom(preview(bright, 7, 1, false, false)));
        assertFalse(preview(bright, 5, 1, false, true).blendsFrom(ready));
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
}
