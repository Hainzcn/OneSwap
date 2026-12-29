package com.oneswap.core;

import com.oneswap.core.PearlBallistics.Intercept;
import com.oneswap.core.PearlBallistics.Launch;
import com.oneswap.core.PearlBallistics.Pearl;
import com.oneswap.core.PearlBallistics.Shot;
import com.oneswap.core.PearlBallistics.Target;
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
            Intercept hit = PearlBallistics.intercept(shooter, pearl, null);
            // 第 7、9 刻的竖直风弹在一个步长内越过整个相交窗口，下一刻才重新有解。
            if (delay == 7 || delay == 9) {
                assertNull(hit);
                assertEquals(-1, PearlBallistics.firstHit(pearl, shooter, new Vec3d(0, 1, 0), 40));
                assertNotNull(PearlBallistics.intercept(shooter, pearl.next(), null));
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
                var target = new Target(new Vec3d(1, 64, 1 + range), new Vec3d(lateral, 0, 0), 12);
                verify(shooter, target, false);
            }
        }
    }

    @Test
    void inheritedMovementAndElevationAreIncluded() {
        verify(new Shot(shooter.eye(), new Vec3d(0.25, 0, 0.15)),
                new Target(new Vec3d(-14, 68, -10), Vec3d.ZERO, 10), false);
        verify(new Shot(shooter.eye(), new Vec3d(0.12, 0.3, 0.2)),
                new Target(new Vec3d(24, 68, 16), Vec3d.ZERO, 12), true);
    }

    @Test
    void unreachableOrExpiredPearlsDoNotSuggestAStraightUpThrow() {
        assertNull(PearlBallistics.plan(shooter, false, new Target(new Vec3d(0, 64, 170), Vec3d.ZERO, 12)));
        assertNull(PearlBallistics.plan(shooter, false, new Target(new Vec3d(0, 164, 16), Vec3d.ZERO, 12)));
        assertNull(PearlBallistics.intercept(shooter,
                new Pearl(new Vec3d(0, 40, 0), new Vec3d(0, -1, 0), 12), null));
        assertNull(PearlBallistics.intercept(shooter,
                new Pearl(new Vec3d(0, 80, 0), Vec3d.ZERO, 61), null));
    }

    private static void verify(Shot shot, Target target, boolean airborne) {
        Launch launch = PearlBallistics.plan(shot, airborne, target);
        assertNotNull(launch, target::toString);
        assertEquals(1, launch.direction().length(), 1e-6);
        assertTrue(launch.delay() >= 1);
        Pearl observed = shot.launch(launch.direction()).advance(launch.delay());
        Shot wind = shot;
        for (int i = 0; i < launch.delay(); i++) {
            wind = wind.next(airborne);
        }
        Target moved = new Target(target.after(launch.delay()), target.velocity(), target.height());
        Intercept hit = PearlBallistics.intercept(wind, observed, moved);
        assertNotNull(hit, target::toString);
        int first = PearlBallistics.firstHit(observed, wind, hit.direction(), 40);
        assertEquals(hit.flightTicks(), first);
        Vec3d above = observed.advance(first).position().subtract(moved.after(first));
        assertTrue(above.horizontalLength() <= 3, above::toString);
        assertTrue(above.y >= 3 && above.y <= 30, above::toString);
    }
}
