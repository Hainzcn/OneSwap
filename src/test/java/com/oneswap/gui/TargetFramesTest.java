package com.oneswap.gui;

import com.oneswap.core.AimSolution;
import com.oneswap.core.CombatScene;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TargetFramesTest {
    private CombatScene.Mark mark(int uuid, double x) {
        return new CombatScene.Mark(17, new UUID(0, uuid), 0xffffff, false, false, true, false,
                false, false, false, new Vec3d(x, 0, 3), null, null);
    }

    @Test
    void markerBoundsScaleWithBothScreenAxes() {
        var edge = new AimProjection.Pixel(30, 15);
        assertTrue(TargetFrames.inside(edge, 400, 200, 85));
        assertFalse(TargetFrames.inside(new AimProjection.Pixel(371, 100), 400, 200, 85));
        assertFalse(TargetFrames.inside(new AimProjection.Pixel(200, 186), 400, 200, 85));
        assertTrue(TargetFrames.inside(new AimProjection.Pixel(399, 1), 400, 200, 100));
        assertFalse(TargetFrames.inside(null, 400, 200, 100));
    }

    @Test
    void interpolationDoesNotBridgeTeleportsOrReusedIds() {
        var a = mark(1, 3);
        var b = mark(2, 7);
        assertEquals(3.25, TargetFrames.prediction(mark(1, 4), a, 0.25f).x);
        assertEquals(6.75, TargetFrames.prediction(mark(2, 6), b, 0.25f).x);
        assertEquals(4, TargetFrames.prediction(mark(2, 4), a, 0.25f).x);
        assertEquals(7, TargetFrames.prediction(mark(1, 7), a, 0.25f).x);
    }

    @Test
    void cornersCloseAtOnePixelGapAndNeverInvert() {
        assertEquals(32, TargetFrames.outerSize(7, Double.POSITIVE_INFINITY));
        assertEquals(24, TargetFrames.outerSize(7, 6));
        assertEquals(17, TargetFrames.outerSize(7, 3));
        assertEquals(11, TargetFrames.outerSize(5, 1));
        for (int inner = 5; inner <= 7; inner++) {
            assertEquals(inner + 4, TargetFrames.outerSize(inner, 0));
            float size = inner + 4;
            for (int i = 1; i <= 100; i++) {
                float next = TargetFrames.outerSize(inner, i * 0.1);
                assertTrue(next >= size);
                size = next;
            }
        }
    }

    @Test
    void diameterCannotExceedTheCurrentAimBound() {
        var motion = new AimMotion();
        assertEquals(10, motion.diameter(10, 10_000_000));
        assertEquals(4, motion.diameter(4, 20_000_000));
        float wider = motion.diameter(10, 30_000_000);
        assertTrue(wider > 4 && wider < 10);
        motion.reset();
        assertEquals(10, motion.diameter(10, 40_000_000));
    }

    @Test
    void confidenceChangesOnlyHueAndPromotionChangesOnlyAlpha() {
        var id = new UUID(0, 7);
        var aim = new AimSolution(new Vec3d(0, 0, 1), 0.03, 1, 0);
        var guide = new CombatScene.Guide(Vec3d.ZERO, aim, 0);
        var old = new CombatScene(1, 1, null, null, List.of(), Map.of(), null, null, Map.of(id, guide), null, true);
        assertEquals(0x59BCF774, AimStyle.tint(0, 0));
        assertEquals(0xFF74F7BC, AimStyle.tint(1, 1));
        for (int i = 0; i <= 20; i++) {
            float t = i / 20f;
            int color = AimStyle.tint(t, 1);
            int r = color >> 16 & 255, g = color >> 8 & 255, b = color & 255;
            assertEquals(247, Math.max(g, Math.max(r, b)));
            assertEquals(116, Math.min(g, Math.min(r, b)));
            assertEquals(255, color >>> 24);
            assertEquals(89, AimStyle.tint(t, 0) >>> 24);
            int promoted = AimStyle.color(id, aim, true, old, t);
            assertEquals(89 + 166 * t, promoted >>> 24, 0.51);
            assertEquals(0x74F7BC, promoted & 0xFFFFFF);
            assertEquals(0x5974F7BC, AimStyle.color(id, aim, false, old, t));
        }
    }

    @Test
    void secondaryDiamondsKeepWorldDirectionAndYieldToPrimary() {
        var a = new CombatScene.Guide(Vec3d.ZERO, new AimSolution(new Vec3d(0, 0, 1), 0.03, 1, 0), 0);
        var b = new CombatScene.Guide(new Vec3d(0.3, 0, 0), new AimSolution(new Vec3d(0.1, 0, 1).normalize(), 0.03, 1, 0), 0);
        Vec3d mid = ForecastHud.interpolate(a, b, 0.5f);
        assertEquals(1, mid.length(), 1e-6);
        assertTrue(mid.x > 0 && mid.x < b.solution().direction().x);
        var moved = new CombatScene.Guide(new Vec3d(5, 0, 0), b.solution(), 0);
        assertSame(b.solution().direction(), ForecastHud.interpolate(a, moved, 0.5f));
        var main = new AimProjection.Pixel(160, 90);
        assertTrue(ForecastHud.overlaps(main, new AimProjection.Pixel(163, 92), 7));
        assertFalse(ForecastHud.overlaps(main, new AimProjection.Pixel(167, 91), 7));
    }
}
