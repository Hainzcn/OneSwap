package com.oneswap.core;

import com.oneswap.core.PearlBallistics.Intercept;
import com.oneswap.core.PearlBallistics.Launch;
import com.oneswap.core.PearlBallistics.Pearl;
import com.oneswap.core.PearlBallistics.Shot;
import com.oneswap.core.PearlBallistics.Target;
import com.oneswap.core.PearlBallistics.Window;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PearlBallisticsTest {
    private final Shot shooter = new Shot(new Vec3d(1, 65.62, 1), Vec3d.ZERO);

    @Test
    void verticalThrowUsesGravityThenDragAndStationaryWindCharge() {
        Pearl initial = shooter.launch(new Vec3d(0, 1, 0));
        assertEquals(65.52, initial.position().y, 1e-6);
        assertEquals(1.47 * 0.99F, initial.next().velocity().y, 1e-8);
        for (int delay = 1; delay <= 10; delay++) {
            Pearl pearl = initial.advance(delay);
            Intercept hit = PearlBallistics.intercept(shooter, pearl, null, 0);
            // 第 7、9 刻的竖直风弹在一个步长内越过整个相交窗口，下一刻才重新有解。
            if (delay == 7 || delay == 9) {
                assertNull(hit);
                assertEquals(-1, PearlBallistics.firstHit(pearl, shooter, new Vec3d(0, 1, 0), 40));
                assertNotNull(PearlBallistics.intercept(shooter, pearl.next(), null, 0));
                continue;
            }
            assertNotNull(hit, "delay=" + delay);
            assertEquals(1, hit.direction().y, 1e-6);
            assertEquals(hit.flightTicks(), PearlBallistics.firstHit(pearl, shooter, hit.direction(), 40));
        }
    }

    @Test
    void diagonalLaunchAndObservedFlightAgreeForMovingAndStationaryPlayers() {
        for (int range : new int[] {8, 12, 16, 24, 30, 36, 42, 48}) {
            for (double lateral : new double[] {0, 0.18, -0.22}) {
                var target = linear(new Vec3d(1, 64, 1 + range), new Vec3d(lateral, 0, 0), 12);
                verify(shooter, target, false);
            }
        }
    }

    @Test
    void inheritedMovementAndElevationAreIncluded() {
        verify(new Shot(shooter.eye(), new Vec3d(0.25, 0, 0.15)),
                linear(new Vec3d(-14, 68, -10), Vec3d.ZERO, 10), false);
        verify(new Shot(shooter.eye(), new Vec3d(0.12, 0.3, 0.2)),
                linear(new Vec3d(24, 68, 16), Vec3d.ZERO, 12), true);
    }

    @Test
    void unreachableOrExpiredPearlsDoNotSuggestAStraightUpThrow() {
        assertNull(PearlBallistics.plan(t -> shooter, linear(new Vec3d(0, 64, 170), Vec3d.ZERO, 12)));
        assertNull(PearlBallistics.plan(t -> shooter, linear(new Vec3d(0, 164, 16), Vec3d.ZERO, 12)));
        assertNull(PearlBallistics.intercept(shooter,
                new Pearl(new Vec3d(0, 40, 0), new Vec3d(0, -1, 0), 12), null, 0));
        assertNull(PearlBallistics.intercept(shooter,
                new Pearl(new Vec3d(0, 80, 0), Vec3d.ZERO, 61), null, 0));
    }

    @Test
    void recomputeAfterDispersionAndDelayedObservation() {
        int early = 0;
        int late = 0;
        for (int distance : new int[] {8, 12, 18, 24, 30, 36, 42, 48}) {
            Target target = linear(new Vec3d(1, 64, distance + 1), Vec3d.ZERO, 12);
            Launch plan = PearlBallistics.plan(t -> shooter, target);
            assertNotNull(plan);
            int age = Math.max(1, plan.delay() - 2);
            int solved = 0;
            for (double vx : new double[] {-0.012, 0, 0.012}) {
                for (double vy : new double[] {-0.012, 0, 0.012}) {
                    for (double vz : new double[] {-0.012, 0, 0.012}) {
                        Pearl shot = shooter.launch(plan.direction());
                        var actual = new Pearl(shot.position(), shot.velocity().add(vx, vy, vz), 0);
                        var observed = actual.advance(age);
                        var window = Window.diagonal(plan.delay() - age);
                        var charge = window.find(t -> shooter, observed, target, true);
                        if (charge == null) {
                            continue;
                        }
                        solved++;
                        int at = age + charge.waitTicks();
                        if (at < plan.delay()) {
                            early++;
                        } else if (at > plan.delay()) {
                            late++;
                        }
                        assertTrue(at >= plan.delay() - 2 && at <= plan.delay() + 6);
                        var hit = charge.intercept();
                        assertEquals(hit.flightTicks(), PearlBallistics.firstHit(actual.advance(at), shooter, hit.direction(), 40));
                        assertTrue(hit.destination().subtract(target.after(0)).horizontalLength() <= 3);
                        var recheck = Window.diagonal(plan.delay() - at).find(t -> shooter, actual.advance(at), target, true);
                        assertNotNull(recheck);
                        assertEquals(0, recheck.waitTicks());
                    }
                }
            }
            assertTrue(solved >= 24, "range=" + distance + ", solved=" + solved);
        }
        assertTrue(early > 0 && late > 0);
    }

    @Test
    void manualWindFieldUsesTheSolvedEncounterAndClipsObstructions() {
        Pearl rising = shooter.launch(new Vec3d(0, 1, 0));
        var charge = Window.manual().find(t -> shooter, rising.advance(7), null, true);
        assertNotNull(charge);
        var field = AimField.wind(charge, (a, b) -> true);
        int mid = AimField.SIZE / 2;
        assertEquals(charge.intercept().hits() / 27F, field.score(mid, mid), 1e-5);
        assertTrue(field.score(mid, mid) > 0);
        var blocked = AimField.wind(charge, (a, b) -> false);
        for (int y = 0; y < AimField.SIZE; y++) {
            for (int x = 0; x < AimField.SIZE; x++) assertEquals(0, blocked.score(x, y));
        }
    }

    @Test
    void manualGuideCanCountDownToANearbyWindowAndVerticalRespectsFixedDelay() {
        Pearl rising = shooter.launch(new Vec3d(0, 1, 0));
        var manual = Window.manual().find(t -> shooter, rising.advance(7), null, true);
        assertNotNull(manual);
        assertEquals(1, manual.waitTicks());
        var vertical = Window.vertical(3).find(t -> shooter, rising.advance(1), null, false);
        assertNotNull(vertical);
        assertEquals(3, vertical.waitTicks());
        assertNull(Window.diagonal(-7).find(t -> shooter, rising.advance(2), null, true));
        assertNull(Window.vertical(-7).find(t -> shooter, rising.advance(2), null, false));
    }

    private static Target linear(Vec3d start, Vec3d velocity, double height) {
        return new Target(t -> start.add(velocity.multiply(t)), height);
    }

    private static void verify(Shot shot, Target target, boolean airborne) {
        Launch launch = PearlBallistics.plan(t -> after(shot, airborne, t), target);
        assertNotNull(launch, target::toString);
        assertEquals(1, launch.direction().length(), 1e-6);
        assertTrue(launch.delay() >= 1);
        Pearl observed = shot.launch(launch.direction()).advance(launch.delay());
        Shot wind = shot;
        for (int i = 0; i < launch.delay(); i++) {
            wind = after(wind, airborne, 1);
        }
        Target moved = new Target(t -> target.after(t + launch.delay()), target.height());
        Intercept hit = PearlBallistics.intercept(wind, observed, moved, 0);
        assertNotNull(hit, target::toString);
        int first = PearlBallistics.firstHit(observed, wind, hit.direction(), 40);
        assertEquals(hit.flightTicks(), first);
        Vec3d above = observed.advance(first).position().subtract(moved.after(first));
        assertTrue(above.horizontalLength() <= 3, above::toString);
        assertTrue(above.y >= 3 && above.y <= 30, above::toString);
    }

    private static Shot after(Shot shot, boolean airborne, int ticks) {
        for (int i = 0; i < ticks; i++) {
            Vec3d v = airborne ? LandingPhysics.nextVelocity(shot.carry(), 0.08) : shot.carry();
            shot = new Shot(shot.eye().add(v), v);
        }
        return shot;
    }
}
