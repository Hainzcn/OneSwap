package com.oneswap.gui;

import com.oneswap.core.AimAssist;
import com.oneswap.core.AimSolution;
import com.oneswap.core.CombatScene;
import com.oneswap.core.MaceWindow;
import com.oneswap.core.ThreatAwareness.BowWarning;
import com.oneswap.core.ThreatAwareness.Tint;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TargetFramesTest {
    private CombatScene.Mark mark(int uuid, double x) {
        return new CombatScene.Mark(17, new UUID(0, uuid), 0xffffff, Tint.NONE, false, true, false,
                false, false, false, new Vec3d(x, 0, 3), null);
    }

    @Test
    void onlyTheCurrentAssistedMarkerGetsAGreenTriangle() {
        var first = new UUID(0, 1);
        var other = new UUID(0, 2);
        for (var mode : AimAssist.Mode.values()) {
            var focus = new AimAssist.Focus(mode, first, 12);
            assertEquals(0xFF60FF87, TargetFrames.indicatorColor(0xFF425A, focus.matches(12, first)));
            assertEquals(0xFFFF425A, TargetFrames.indicatorColor(0xFF425A, focus.matches(13, other)));
            assertEquals(0xFFFFD65A, TargetFrames.indicatorColor(0xFFD65A, focus.matches(12, other)));
        }
    }

    @Test
    void cursorHitsIncludeTheWholeInnerSquareAtItsRenderedSize() {
        assertTrue(TargetFrames.intersectsCursor(new AimProjection.Pixel(200, 100), 5, 400, 200));
        assertTrue(TargetFrames.intersectsCursor(new AimProjection.Pixel(203.5f, 96.5f), 7, 401, 201));
        assertFalse(TargetFrames.intersectsCursor(new AimProjection.Pixel(203.5f, 96.5f), 5, 401, 201));
        assertFalse(TargetFrames.intersectsCursor(new AimProjection.Pixel(200, 105), 9, 400, 200));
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
        assertEquals(3.25, CombatFrame.prediction(mark(1, 4), a, 0.25f).x);
        assertEquals(6.75, CombatFrame.prediction(mark(2, 6), b, 0.25f).x);
        assertEquals(4, CombatFrame.prediction(mark(2, 4), a, 0.25f).x);
        assertEquals(7, CombatFrame.prediction(mark(1, 7), a, 0.25f).x);
    }

    @Test
    void meleeTriggersImmediatelyAtAnyHoverStateAndKeepsIdentityOpacity() {
        for (float size : new float[] {5, 6, 7, 9}) {
            for (boolean hover : new boolean[] {false, true}) {
                assertEquals(9, TargetFrames.innerSize(size, hover, true, 0));
                assertEquals(9, TargetFrames.innerSize(size, hover, true, 1));
            }
        }
        assertEquals(153, TargetFrames.opacity(9, false));
        assertEquals(255, TargetFrames.opacity(9, true));
        assertEquals(7, TargetFrames.innerSize(9, true, false, 1));
        assertEquals(5, TargetFrames.innerSize(9, false, false, 1));
        assertEquals(6, TargetFrames.innerSize(5, true, false, 0.5f));
        assertEquals(77, TargetFrames.opacity(5, false));
    }

    @Test
    void meleeStaysOnTheBodyEvenWhenARangedPredictionExists() {
        var target = new CombatScene.Mark(17, new UUID(0, 1), 0xffffff, Tint.NONE, false, true, false,
                false, false, false, new Vec3d(5, 0, 3), new MaceWindow.Timing(4, 6, 4, false, false, false, 0));
        assertNull(CombatFrame.prediction(target, mark(1, 4), 0.5f));
    }

    @Test
    void leadBringsCornersToTheFrameWithoutGivingAReadySignal() {
        assertEquals(32, TargetFrames.outerSize(1));
        assertEquals(21.5, TargetFrames.outerSize(0.5));
        float inner = TargetFrames.innerSize(5, false, true, 0);
        float size = TargetFrames.outerSize(0);
        assertEquals(inner + 2, size);
        for (int i = 1; i <= 100; i++) {
            float next = TargetFrames.outerSize(i * 0.01);
            assertEquals(0.21, next - size, 1e-5);
            size = next;
        }
        for (boolean shield : new boolean[] {false, true}) {
            var timing = new MaceWindow.Timing(4.5, 6, 4, shield, false, false, 0.05);
            assertTrue(timing.countdown(0.25f) > 0);
            assertTrue(TargetFrames.outerSize(timing.opening(0.25f)) > inner + 2);
            assertEquals(0, timing.countdown(0.5f));
            assertFalse(timing.inRange());
            assertEquals(inner + 2, TargetFrames.outerSize(timing.opening(0.5f)));
        }
    }

    @Test
    void glideRequiresDetachingBeforeEitherSmashColorAppears() {
        for (boolean shield : new boolean[] {false, true}) {
            var diving = new MaceWindow.Timing(0, 3, 4, shield, false, true, 0);
            var released = new MaceWindow.Timing(0, 3, 4, shield, false, false, 0);
            assertEquals(0xFF65B6FF, TargetFrames.signalColor(diving, 0));
            var closing = new MaceWindow.Timing(0, 1, 4, shield, false, true, 0);
            assertNotEquals(TargetFrames.signalColor(closing, 0), TargetFrames.signalColor(closing, 0.5f));
            assertEquals(0xFFFF9B42, TargetFrames.signalColor(closing, 1));
            assertEquals(shield ? 0xFFFFD65A : 0xFF60FF87, TargetFrames.signalColor(released, 0));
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
        var old = new CombatScene(1, 1, null, List.of(), Map.of(), null, null, Map.of(id, guide), Set.of(), null, true, Map.of(), Map.of(), Map.of(), null, List.of());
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
        var main = HudLayout.Shape.diamond(160, 90, 8);
        assertTrue(main.intersects(HudLayout.Shape.diamond(163, 92, 6)));
        assertFalse(main.intersects(HudLayout.Shape.diamond(167, 91, 6)));
    }

    @Test
    void cornersDoNotOccupyTheWholeMeleeAreaAndHiddenMarksLeaveNoClaim() {
        var waiting = new MaceWindow.Timing(10, 16, 4, false, false, true, 1);
        var bounds = TargetFrames.bounds(new AimProjection.Pixel(50, 50), 9, true, true, waiting, 0);
        assertTrue(bounds.stream().noneMatch(s -> s.intersects(HudLayout.Shape.square(60, 50, 5))));
        assertTrue(bounds.stream().anyMatch(s -> s.intersects(HudLayout.Shape.square(65, 65, 4))));
        assertTrue(bounds.stream().anyMatch(s -> s.intersects(HudLayout.Shape.square(50, 41, 3))));
        var layout = new HudLayout();
        var visible = new java.util.ArrayList<Integer>();
        UUID primary = new UUID(2, 8);
        layout.add(new UUID(2, 1), HudLayout.Layer.NORMAL, 0, List.of(HudLayout.Shape.square(54, 50, 6)), () -> fail());
        layout.add(primary, HudLayout.Layer.AIM, 0, List.of(HudLayout.Shape.diamond(50, 50, 6)), () -> visible.add(1));
        layout.add(new UUID(2, 3), HudLayout.Layer.NORMAL, 0, List.of(HudLayout.Shape.square(58, 50, 5)), () -> visible.add(3));
        layout.add(primary, HudLayout.Layer.PRIMARY, 0, List.of(HudLayout.Shape.square(50, 50, 6)), () -> visible.add(2));
        layout.render();
        assertEquals(List.of(3, 2, 1), visible);
    }

    @Test
    void lethalCornersOccupyOnlyTheirLinesAndUnreachableTargetsKeepOnlyInnerMark() {
        var corners = new java.util.ArrayList<HudLayout.Shape>();
        var center = new AimProjection.Pixel(50, 50);
        TargetFrames.cornerBounds(corners, center, 13, false);
        assertTrue(corners.stream().anyMatch(s -> s.intersects(HudLayout.Shape.square(44, 44, 1))));
        assertFalse(corners.stream().anyMatch(s -> s.intersects(HudLayout.Shape.square(50, 44, 1))));
        var absent = TargetFrames.bounds(center, 5, false, false, null, 0);
        assertEquals(List.of(HudLayout.Shape.square(50, 50, 5)), absent);
    }

    private CombatScene.Mark archer(int ticks, MaceWindow.Timing timing) {
        return new CombatScene.Mark(17, new UUID(2, 1), 0xFFFFFF, new BowWarning(ticks), true, true,
                false, false, false, false, null, timing);
    }

    @Test
    void bowWarningIsAnIndependentYellowGlyphAndYieldsToRed() {
        var warning = archer(200, null);
        assertEquals(HudLayout.Layer.YELLOW, TargetFrames.priority(warning, false, false));
        assertEquals(HudLayout.Layer.LOCK, TargetFrames.priority(warning, false, true));
        var glyph = TargetFrames.bowGlyph(warning, 5, false, false, 0);
        assertEquals(0, glyph.x());
        assertEquals(-9, glyph.top());
        assertEquals(-9.25f, TargetFrames.bowGlyph(warning, 5.5f, false, false, 0).top());
        assertEquals(0xFFFFD65A, glyph.color());
        assertEquals(0x80FFD65A, TargetFrames.bowGlyph(archer(5, null), 5, false, false, 0).color());
        assertNull(TargetFrames.bowGlyph(archer(1, null), 5, false, false, 1));
        assertNull(TargetFrames.bowGlyph(mark(1, 0), 5, false, false, 0));
        for (var tint : List.of(Tint.RED, Tint.YELLOW)) {
            var existing = new CombatScene.Mark(3, new UUID(0, 3), 0xFF425A, tint, tint == Tint.RED, true,
                    false, false, false, false, null, null);
            assertNull(TargetFrames.bowGlyph(existing, 7, true, false, 0));
        }
    }

    @Test
    void exclamationClearsTrianglesHealthFlashAndSmashFrames() {
        var point = new AimProjection.Pixel(100, 50);
        var timing = new MaceWindow.Timing(4, 6, 4, false, false, true, 0);
        for (boolean melee : List.of(false, true)) {
            for (boolean locked : List.of(false, true)) {
                var warning = archer(200, melee ? timing : null);
                float size = melee ? 9 : locked ? 7 : 5;
                for (float progress : new float[]{0, 0.5f, 1}) {
                    var glyph = TargetFrames.bowGlyph(warning, size, locked, true, progress);
                    assertEquals(locked ? 4 : 0, glyph.x());
                    var occupied = TargetFrames.bounds(point, size, locked, melee, warning.timing(), progress);
                    TargetFrames.cornerBounds(occupied, point, size + 4, false);
                    var bounds = glyph.bounds(point);
                    assertEquals(0.5f, bounds.dx());
                    assertEquals(2.5f, bounds.dy());
                    assertTrue(occupied.stream().noneMatch(bounds::intersects));
                }
            }
        }
    }

    @Test
    void redMarkersDisplaceWarningsWhichDisplaceOrdinaryMarkers() {
        var layout = new HudLayout();
        var yellow = new CombatScene.Mark(2, new UUID(0, 2), 0xFFD65A, Tint.YELLOW, false, true, false,
                false, false, false, null, null);
        var red = new CombatScene.Mark(3, new UUID(0, 3), 0xFF425A, Tint.RED, false, true, false,
                false, false, false, null, null);
        assertEquals(HudLayout.Layer.YELLOW, TargetFrames.priority(yellow, false, false));
        var drawn = new java.util.ArrayList<Integer>();
        var box = List.of(HudLayout.Shape.square(40, 40, 5));
        var ordinary = mark(1, 0);
        for (var current : List.of(ordinary, yellow, red)) {
            drawn.clear();
            for (var candidate : List.of(ordinary, yellow, red)) {
                layout.add(candidate.uuid(), TargetFrames.priority(candidate, false, false), 0, box,
                        () -> drawn.add(candidate.id()));
                if (candidate == current) break;
            }
            layout.render();
            assertEquals(List.of(current.id()), drawn);
        }
    }

    @Test
    void actualAndImminentWindowsPrecedeLocksAndOrdinaryEnemyMarks() {
        var imminent = new CombatScene.Mark(1, new UUID(2, 1), 1, Tint.NONE, false, true, false, false, false,
                false, null, new MaceWindow.Timing(4, 6, 4, false, false, true, 0));
        assertEquals(HudLayout.Layer.IMMINENT, TargetFrames.priority(imminent, false, false));
        assertEquals(HudLayout.Layer.ASSIST, TargetFrames.priority(imminent, true, true));
        assertTrue(HudLayout.Layer.IMMINENT.compareTo(HudLayout.Layer.LOCK) < 0);
        assertTrue(HudLayout.Layer.LOCK.compareTo(HudLayout.Layer.RED) < 0);
    }

    @Test
    void imminentWarningsWinEvenWhenThePreviousArrivalWasAlmostAsEarly() {
        var layout = new HudLayout();
        var a = new UUID(1, 1);
        var b = new UUID(1, 2);
        var square = List.of(HudLayout.Shape.square(30, 45, 20));
        var seen = new java.util.ArrayList<UUID>();
        layout.add(a, HudLayout.Layer.WARNING, 4.25, square, () -> seen.add(a));
        layout.render();
        layout.add(a, HudLayout.Layer.WARNING, 3.25, square, () -> fail());
        layout.add(b, HudLayout.Layer.WARNING, 3.15, square, () -> seen.add(b));
        layout.render();
        assertEquals(List.of(a, b), seen);
        layout.add(a, HudLayout.Layer.LOCK, 0.1, square, () -> seen.add(a));
        layout.render();
        layout.add(a, HudLayout.Layer.LOCK, 0.1, square, () -> seen.add(a));
        layout.add(b, HudLayout.Layer.LOCK, 0, square, () -> fail());
        layout.render();
        assertEquals(List.of(a, b, a, a), seen);
    }

    @Test
    void viewportEdgeUsesTheBodyAndNeverTheMarkerBand() {
        var p = new AimProjection.Pixel(319, 179);
        assertFalse(TargetFrames.inside(p, 320, 180, 85));
        assertFalse(TargetFrames.outside(p, 320, 180, true));
        assertFalse(AimProjection.place(159, 89, false, 320, 180).edge());
        assertTrue(TargetFrames.outside(null, 320, 180, false));
        for (int sign : new int[]{-1, 1}) {
            for (int y : new int[]{-1, 1}) {
                assertTrue(AimProjection.place(sign * 182, y * 112, false, 320, 180).edge());
                assertFalse(AimProjection.place(sign * 182, y * 112, false, 640, 360).edge());
            }
        }
    }
}
