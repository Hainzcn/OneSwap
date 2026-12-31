package com.oneswap.core;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static com.oneswap.core.AirLanding.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class AirLandingTest {
    private static final Vec3d START = new Vec3d(0, 0.025, 0);
    private static final Vec3d FORWARD = new Vec3d(0, 0, 1);

    @Test
    void everyKeyPairMatchesTheHorizontalViewAndPitchChangesMagnitude() {
        assertNull(LungeDirection.impulse(0, 0, 0));
        assertNull(LungeDirection.impulse(-90, 90, 3));
        for (int forward = -1; forward <= 1; forward++) {
            for (int side = -1; side <= 1; side++) {
                float offset = LungeDirection.yawOffset(forward, side);
                var unit = forward == 0 && side == 0 ? FORWARD : new Vec3d(side, 0, forward).normalize();
                for (int level = 1; level <= 3; level++) {
                    var actual = LungeDirection.impulse(0, offset, level);
                    assertEquals(0, actual.distanceTo(unit.multiply(level * 0.458)), 0.0003);
                    var lowered = LungeDirection.impulse(60, offset + 90, level);
                    assertEquals(0, lowered.y, 0);
                    assertEquals(0, lowered.distanceTo(unit.rotateY((float) -Math.PI / 2).multiply(level * 0.229)), 0.0003);
                }
            }
        }
    }

    @Test
    void impulseIsAppliedOnceAndLeavesTheUnboostedPathIntact() {
        Vec3d feet = new Vec3d(0, 6, 0);
        var body = Box.of(feet.add(0, 0.9, 0), 0.6, 1.8, 0.6);
        var speed = new Vec3d(0.2, 0.4, 0.1);
        var first = new PlayerPath.Frame(body, feet.add(0, 1.62, 0), speed, speed, false, true);
        var steering = PlayerPath.airControl(1, 0, 90, false);
        assertEquals(0, steering.distanceTo(new Vec3d(0, 0, 0.02)), 1e-6);
        assertEquals(0.026, PlayerPath.airControl(1, 1, 0, true).length(), 1e-6);
        var path = new PlayerPath(first, PlayerPath.falling(0.08, steering),
                (box, v) -> new Vec3d(v.x, Math.max(-box.minY, v.y), v.z));
        var boost = LungeDirection.impulse(0, 0, 2);
        var boosted = path.impulse(boost);
        var arrival = boosted.landing(80);
        var normal = path.landing(80);
        assertNotNull(arrival);
        assertEquals(normal.tick(), arrival.tick());
        assertEquals(0, normal.feet().y, 1e-6);
        assertSame(first, path.at(0));
        assertEquals(0.12, path.at(1).feet().z, 1e-6);
        double extra = 0.916 * (1 - Math.pow(0.91, arrival.tick())) / 0.09;
        assertEquals(extra, arrival.feet().z - normal.feet().z, 1e-5);
        var wall = new PlayerPath(first, PlayerPath.falling(0.08, steering), (box, v) ->
                new Vec3d(v.x, Math.max(-box.minY, v.y), Math.min(2 - box.maxZ, v.z)));
        assertEquals(1.7, wall.impulse(boost).landing(80).feet().z, 1e-6);
    }

    @Test
    void glideFoldAndLungeMoveContinuouslyAcrossFramesOnTheSameSurface() {
        for (var kind : AirLanding.Kind.values()) {
            var prior = AirLanding.mark(kind, START, 0.6, 15, Vec3d.ZERO, null, p -> true);
            var next = AirLanding.mark(kind, START.add(1, 0, 0), 0.6, 14, Vec3d.ZERO, prior, p -> true);
            for (int frames : new int[]{2, 3, 7, 12}) {
                for (int i = 0; i <= frames; i++) {
                    assertEquals((double) i / frames, next.center((float) i / frames).x, 1e-7);
                }
            }
        }
    }

    @Test
    void gapsCliffsSuddenBoostsAndPoseChangesCannotDragAMarkerAcrossAir() {
        var prior = AirLanding.mark(GLIDE, START, 0.6, 12, Vec3d.ZERO, null, p -> true);
        var point = START.add(2, 0, 0);
        var gap = AirLanding.mark(GLIDE, point, 0.6, 11, Vec3d.ZERO, prior, p -> p.x != 1);
        assertEquals(point, gap.center(0));
        for (var mark : new AirLanding.Mark[]{
                AirLanding.mark(GLIDE, point.add(0, 1, 0), 0.6, 12, Vec3d.ZERO, prior, p -> true),
                AirLanding.mark(FOLD, point, 0.6, 12, Vec3d.ZERO, prior, p -> true),
                AirLanding.mark(GLIDE, point, 0.6, 4, Vec3d.ZERO, prior, p -> true),
                AirLanding.mark(GLIDE, point, 0.6, 12, FORWARD, prior, p -> true)}) {
            assertEquals(mark.feet(), mark.center(0.2f));
        }
        var next = new AirLanding(prior, null, Vec3d.ZERO, FORWARD, FORWARD);
        var body = Box.of(new Vec3d(0, 0.9, 0), 0.6, 1.8, 0.6);
        var frame = new PlayerPath.Frame(body, Vec3d.ZERO, FORWARD, FORWARD, false, true);
        assertTrue(next.continues(frame, FORWARD));
        assertFalse(next.continues(frame, FORWARD.negate()));
        assertFalse(next.continues(new PlayerPath.Frame(body, Vec3d.ZERO, FORWARD, Vec3d.ZERO, false, true), FORWARD));
    }
}
