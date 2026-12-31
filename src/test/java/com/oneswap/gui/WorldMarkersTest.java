package com.oneswap.gui;

import com.oneswap.core.AimGuide;
import com.oneswap.core.AirLanding;
import com.oneswap.core.IncomingAim;
import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.ProjectileForecast.Prediction;
import com.oneswap.core.ProjectileForecast.Evidence;
import com.oneswap.core.ProjectileForecast.Risk;
import com.oneswap.core.ProjectileForecast.Source;
import com.oneswap.gui.WorldLines.Fade;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class WorldMarkersTest {
    private static final Vec3d ORIGIN = new Vec3d(0, 2, 0);
    private static final Vec3d HIT = new Vec3d(-1.3, 0, -2.3);
    private static final Box BOX = new Box(1.5, 0.25, -3.25, 2.1, 2.05, -2.65);

    private static Prediction pearl(int id, Source source, Vec3d point, Direction side, Box arrival) {
        return new Prediction(id, new UUID(1, 2), Kind.PEARL, source, ORIGIN, ORIGIN.subtract(point).normalize(),
                point, side, arrival, 2.5, 1.5, Risk.NONE, Evidence.CONTACT, List.of(ORIGIN, ORIGIN.lerp(point, 0.5), point), true, false);
    }

    private static Vec3d center(WorldMarkers.Face face) {
        return face.a().add(face.b()).add(face.c()).add(face.d()).multiply(0.25);
    }

    private static double area(WorldMarkers.Face f) {
        var diagonal = f.c().subtract(f.a());
        return (diagonal.crossProduct(f.b().subtract(f.a())).length()
                + diagonal.crossProduct(f.d().subtract(f.a())).length()) / 2;
    }

    @Test
    void landingIsAnInterpolatedHalfTransparentSquareWithoutLines() {
        var feet = new Vec3d(-1.75, 8.525, 3.13);
        var mark = new AirLanding(feet.add(0.8, 0, 0.2), feet, 0.6, 9, false, Vec3d.ZERO, Vec3d.ZERO, Vec3d.ZERO);
        var result = new WorldMarkers();
        result.landing(mark, 0.5f);
        assertTrue(result.strokes.isEmpty());
        assertEquals(1, result.faces.size());
        var face = result.faces.getFirst();
        assertEquals(0x8051D9F3, face.color());
        assertEquals(0, center(face).distanceTo(mark.center(0.5f)), 1e-8);
        assertEquals(0.36, area(face), 1e-8);
        assertEquals(0.6, face.a().distanceTo(face.b()), 1e-8);
        for (Vec3d point : List.of(face.a(), face.b(), face.c(), face.d())) assertEquals(feet.y, point.y);
    }

    @Test
    void teleportOutlineHasTwelveSolidEdgesAtStandingDimensionsAndNoOtherDecoration() {
        var result = new WorldMarkers();
        var pearl = pearl(8, Source.HOSTILE, HIT, Direction.UP, BOX);
        result.projectile(new CombatFrame.Projectile(pearl, null, ORIGIN, true, false), 1);
        assertEquals(1, result.faces.size());
        assertEquals(13, result.strokes.size());
        var path = result.strokes.getFirst();
        assertFalse(path.dashed());
        assertEquals(0xDCFF86BD, path.color());
        assertEquals(Fade.CAMERA, path.fade());
        assertEquals(pearl.path(), path.points());
        var degree = new HashMap<Vec3d, Integer>();
        var edges = new HashSet<Set<Vec3d>>();
        for (var edge : result.strokes.subList(1, 13)) {
            assertFalse(edge.dashed());
            assertEquals(Fade.NONE, edge.fade());
            assertEquals(path.color(), edge.color());
            var a = edge.points().getFirst();
            var b = edge.points().getLast();
            assertTrue(edges.add(Set.of(a, b)));
            degree.merge(a, 1, Integer::sum);
            degree.merge(b, 1, Integer::sum);
            assertEquals(a.y == b.y ? 0.6 : 1.8, a.distanceTo(b), 1e-8);
        }
        assertEquals(8, degree.size());
        for (var point : degree.keySet()) {
            assertEquals(3, degree.get(point));
            assertTrue(point.x == BOX.minX || point.x == BOX.maxX);
            assertTrue(point.y == BOX.minY || point.y == BOX.maxY);
            assertTrue(point.z == BOX.minZ || point.z == BOX.maxZ);
        }
    }

    @Test
    void selfPearlHasOnlyThePurplePatchAndTheFlightBeforeAndAfterRelease() {
        for (int id : new int[]{-1, 7}) {
            for (var side : Direction.values()) {
                var result = new WorldMarkers();
                var pearl = pearl(id, Source.SELF, HIT, side, null);
                result.projectile(new CombatFrame.Projectile(pearl, null, ORIGIN, true, false), 1);
                assertEquals(1, result.strokes.size());
                var line = result.strokes.getFirst();
                assertEquals(id == -1, line.dashed());
                assertEquals(0xDCCF94FF, line.color());
                assertEquals(Fade.CAMERA, line.fade());
                assertEquals(1, result.faces.size());
                var face = result.faces.getFirst();
                assertEquals(0x80CF94FF, face.color());
                assertEquals(0.4, face.a().distanceTo(face.b()), 1e-9);
                assertEquals(0.16, area(face), 1e-9);
                assertEquals(0, center(face).distanceTo(HIT.add(Vec3d.of(side.getVector()).multiply(0.015))), 1e-9);
            }
        }
    }

    @Test
    void launchedPearlStartsAtTheInterpolatedEntityAndHasOnePatchOnAnyHitFace() {
        var position = ORIGIN.add(0, 0, 0.1);
        for (var side : Direction.values()) {
            var result = new WorldMarkers();
            var pearl = pearl(8, Source.HOSTILE, HIT, side, null);
            result.projectile(new CombatFrame.Projectile(pearl, null, position, true, false), 0.3f);
            assertEquals(1, result.strokes.size());
            var path = result.strokes.getFirst();
            assertFalse(path.dashed());
            assertEquals(position, path.points().getFirst());
            assertEquals(HIT, path.points().getLast());
            assertEquals(1, result.faces.size());
            var face = result.faces.getFirst();
            var normal = Vec3d.of(side.getVector());
            assertEquals(0x80FF86BD, face.color());
            assertEquals(0, center(face).distanceTo(HIT.add(normal.multiply(0.015))), 1e-9);
            assertEquals(0.24 * 0.24, area(face), 1e-9);
            for (var p : List.of(face.a(), face.b(), face.c(), face.d())) {
                assertEquals(0.015, p.subtract(HIT).dotProduct(normal), 1e-9);
            }
        }
    }

    @Test
    void faceAndBodyMoveTogetherOnlyAcrossCompatibleHits() {
        var old = pearl(5, Source.HOSTILE, HIT, Direction.UP, BOX);
        var delta = new Vec3d(0.4, 0, 0);
        var next = pearl(5, Source.HOSTILE, HIT.add(delta), Direction.UP, BOX.offset(delta));
        assertTrue(WorldMarkers.connects(old, next));
        var result = new WorldMarkers();
        result.projectile(new CombatFrame.Projectile(next, old, ORIGIN, true, false), 0.25f);
        assertEquals(0, HIT.add(0.1, 0, 0).distanceTo(result.strokes.getFirst().points().getLast()), 1e-8);
        assertEquals(BOX.minX + 0.1, result.strokes.get(1).points().getFirst().x, 1e-8);
        assertEquals(0, center(result.faces.getFirst()).distanceTo(HIT.add(0.1, 0.015, 0)), 1e-8);
        assertFalse(WorldMarkers.connects(old, pearl(-1, Source.SELF, HIT, Direction.UP, BOX)));
        assertFalse(WorldMarkers.connects(old, pearl(5, Source.HOSTILE, HIT.add(0, 1, 0), Direction.UP, BOX)));
        assertFalse(WorldMarkers.connects(old, pearl(5, Source.HOSTILE, HIT, Direction.UP, null)));
        assertFalse(WorldMarkers.connects(old, pearl(5, Source.HOSTILE, HIT, Direction.WEST, null)));
    }

    @Test
    void incomingPreviewUsesOneRedDashedStrokeAllTheWayToFirstContact() {
        var id = new UUID(1, 2);
        var direction = HIT.subtract(ORIGIN).normalize();
        var miss = new IncomingAim(5, id, Kind.ARROW, null, direction, List.of(ORIGIN, HIT.add(0.5, 0, 0)), false);
        var hit = new IncomingAim(5, id, Kind.ARROW, null, direction, List.of(ORIGIN, ORIGIN.lerp(HIT, 0.3), HIT), true);
        for (var aim : List.of(hit, miss)) {
            var result = new WorldMarkers();
            result.incoming(aim, null, 0.25f);
            assertEquals(1, result.strokes.size());
            var stroke = result.strokes.getFirst();
            assertTrue(stroke.dashed());
            assertEquals(aim == hit ? 0xEFFF4250 : 0x69FFB766, stroke.color());
            assertEquals(aim == hit ? Fade.DIRECT : Fade.CAMERA, stroke.fade());
            assertEquals(aim.path(), stroke.points());
            assertTrue(result.faces.isEmpty());
        }
    }

    @Test
    void directShotsAreEntirelyRedEvenWithoutTheSeparateWarning() {
        var points = List.of(ORIGIN, ORIGIN.lerp(HIT, 0.1), ORIGIN.lerp(HIT, 0.2),
                ORIGIN.lerp(HIT, 0.3), ORIGIN.lerp(HIT, 0.7), HIT);
        var danger = new Prediction(5, new UUID(1, 5), Kind.TRIDENT, Source.HOSTILE, ORIGIN, new Vec3d(0, 1, 0),
                HIT, null, null, 4.5, 1.5, Risk.DIRECT, Evidence.CONTACT, points, false, false);
        for (boolean whole : new boolean[]{true, false}) {
            for (boolean warn : new boolean[]{true, false}) {
                if (!whole && !warn) continue;
                var result = new WorldMarkers();
                result.projectile(new CombatFrame.Projectile(danger, null, ORIGIN, whole, warn), 0.5f);
                assertEquals(1, result.strokes.size());
                var stroke = result.strokes.getFirst();
                assertFalse(stroke.dashed());
                assertEquals(whole ? points : points.subList(2, 6), stroke.points());
                assertEquals(0xEFFF4250, stroke.color());
                assertEquals(Fade.DIRECT, stroke.fade());
                assertTrue(result.faces.isEmpty());
            }
        }
        var blast = new Prediction(6, new UUID(1, 6), Kind.WIND, Source.HOSTILE, ORIGIN, new Vec3d(0, 1, 0),
                HIT, Direction.UP, null, 4.5, 1.5, Risk.BLAST, Evidence.CONTACT, points, true, false);
        var result = new WorldMarkers();
        result.projectile(new CombatFrame.Projectile(blast, null, ORIGIN, true, true), 1);
        assertEquals(2, result.strokes.size());
        assertEquals(points.subList(0, 3), result.strokes.getFirst().points());
        assertEquals(points.subList(2, 6), result.strokes.getLast().points());
        assertEquals(AimStyle.danger(Risk.BLAST), result.strokes.getLast().color());
        assertTrue(result.strokes.stream().allMatch(s -> !s.dashed() && s.fade() == Fade.CAMERA));
        assertEquals(1, result.faces.size());
    }

    @Test
    void warningTailHasNoLineAcrossTheMissingFlightAndNoContactBeyondTheVisiblePath() {
        var tail = List.of(ORIGIN.lerp(HIT, 0.6), ORIGIN.lerp(HIT, 0.8), ORIGIN.lerp(HIT, 0.95));
        var shot = new Prediction(2, new UUID(1, 2), Kind.ARROW, Source.UNKNOWN, ORIGIN, new Vec3d(0, 1, 0),
                HIT, null, null, 8.5, 2.7, Risk.DIRECT, Evidence.CONTACT, tail, false, false);
        var result = new WorldMarkers();
        result.projectile(new CombatFrame.Projectile(shot, null, ORIGIN.add(0, 0, 1), false, true), 0.5f);
        assertEquals(1, result.strokes.size());
        assertEquals(tail, result.strokes.getFirst().points());
        assertTrue(result.faces.isEmpty());
        var clipped = new WorldMarkers();
        clipped.projectile(new CombatFrame.Projectile(shot, null, ORIGIN, true, false), 0.5f);
        assertTrue(clipped.faces.isEmpty());
    }

    @Test
    void rescueUsesOnlyGroundFillWhileWindInterceptRetainsADashedBoundary() {
        var area = new AimGuide.Area(Box.of(HIT, 1, 0, 1), 4, 0.5);
        for (var kind : List.of(AimGuide.Kind.WATER, AimGuide.Kind.WIND, AimGuide.Kind.SNOW)) {
            var result = new WorldMarkers();
            result.area(area, kind, 0xFF85D5FF);
            assertTrue(result.strokes.isEmpty());
            assertEquals(1, result.faces.size());
            assertEquals(0x8085D5FF, result.faces.getFirst().color());
            assertEquals(1, area(result.faces.getFirst()), 1e-8);
        }
        for (var kind : List.of(AimGuide.Kind.CHARGE, AimGuide.Kind.COUNTDOWN, AimGuide.Kind.PEARL)) {
            var result = new WorldMarkers();
            result.area(area, kind, 0xFF85D5FF);
            assertTrue(result.faces.isEmpty());
            assertEquals(1, result.strokes.size());
            var stroke = result.strokes.getFirst();
            assertTrue(stroke.dashed());
            assertEquals(5, stroke.points().size());
            assertEquals(stroke.points().getFirst(), stroke.points().getLast());
        }
    }
}
