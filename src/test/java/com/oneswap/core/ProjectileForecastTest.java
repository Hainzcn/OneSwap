package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ProjectileForecast.*;
import com.oneswap.core.ThreatAwareness.Phase;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileForecastTest {
    private static final UUID SELF = new UUID(1, 2);
    private static final UUID OTHER = new UUID(2, 3);
    private static final Terrain OPEN = (from, to, tick) -> null;
    private static final Options ALL = new Options(true, true, true, true, true, false);

    private static PlayerPath player(double speed) {
        var v = new Vec3d(speed, 0, 0);
        return new PlayerPath(new PlayerPath.Frame(new Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3),
                new Vec3d(0, 1.62, 0), v, v, true, true), (step, tick) -> step, (box, step) -> step);
    }

    private static Launch shot(int id, Kind kind, Source source, double x) {
        Vec3d origin = new Vec3d(x, 1.5, 9);
        return new Launch(id, new UUID(5, id), kind, source, origin, new Vec3d(0, 0, -3),
                8, Set.of(source == Source.SELF ? SELF : OTHER), true, Box.of(origin, 0.25, 0.25, 0.25), 0);
    }

    private static Terrain wall(int t, ProjectilePath.Type type) {
        return (from, to, tick) -> tick == t ? new ProjectilePath.Hit(type, null, from.lerp(to, 0.5), t + 0.5) : null;
    }

    @Test
    void earlyBlockBodiesStrafingAndUnknownChunksTerminateTheThreat() {
        for (Kind kind : new Kind[]{Kind.ARROW, Kind.TRIDENT, Kind.WIND}) {
            var arrow = shot(1, kind, Source.HOSTILE, 0);
            var direct = ProjectileForecast.solve(arrow, List.of(), SELF, player(0), OPEN, ALL);
            assertEquals(Risk.DIRECT, direct.risk());
            assertTrue(direct.time() < 3);
            assertTrue(direct.credible());
            var missed = ProjectileForecast.solve(arrow, List.of(), SELF, player(0.65), OPEN, ALL);
            assertFalse(missed.danger());
            assertFalse(ProjectileForecast.solve(shot(3, kind, Source.HOSTILE, 0.7),
                    List.of(), SELF, player(0), OPEN, ALL).danger());
            var blocked = ProjectileForecast.solve(arrow, List.of(), SELF, player(0), wall(0, ProjectilePath.Type.BLOCK), ALL);
            assertFalse(blocked.danger());
            assertEquals(0.5, blocked.time());
            var unknown = ProjectileForecast.solve(arrow, List.of(), SELF, player(0), wall(1, ProjectilePath.Type.UNKNOWN), ALL);
            assertFalse(unknown.danger());
            assertNull(unknown.impact());
            assertEquals(2, unknown.path().size());
            var front = new ProjectilePath.Body(OTHER, Box.of(new Vec3d(0, 1, 6), 0.6, 2, 0.6), Vec3d.ZERO, null);
            var first = ProjectileForecast.solve(arrow, List.of(front), SELF, player(0), OPEN, ALL);
            assertFalse(first.danger());
            assertTrue(first.time() < 1);
        }
    }

    @Test
    void twoPearlsAreIndependentAndWallContactHasNoTeleportMarker() {
        var wall = wall(3, ProjectilePath.Type.BLOCK);
        var own = ProjectileForecast.solve(shot(1, Kind.PEARL, Source.SELF, 2), List.of(), SELF, player(0), wall, ALL);
        var other = ProjectileForecast.solve(shot(2, Kind.PEARL, Source.HOSTILE, -2), List.of(), SELF, player(0), wall, ALL);
        assertNotEquals(own.uuid(), other.uuid());
        assertEquals(2, own.impact().x);
        assertEquals(-2, other.impact().x);
        assertNull(own.arrival());
        assertEquals(1.5 - 0.03 * 0.99F, own.path().get(1).y, 1e-8);
        var ground = new Terrain() {
            public ProjectilePath.Hit block(Vec3d from, Vec3d to, int t) {
                var hit = wall.block(from, to, t);
                return hit == null ? null : new ProjectilePath.Hit(hit.type(), null, hit.position(), hit.time(), Direction.UP);
            }
            public Box standing(Launch launch, Vec3d from) {
                assertNotEquals(Source.SELF, launch.source());
                return launch.id() == 3 ? null : Box.of(from.add(0, 0.9, 0), 0.6, 1.8, 0.6);
            }
        };
        for (int id : new int[]{-1, 1}) {
            var self = ProjectileForecast.solve(shot(id, Kind.PEARL, Source.SELF, 2), List.of(), SELF, player(0), ground, ALL);
            assertTrue(self.showsImpact());
            assertNull(self.arrival());
            assertEquals(Direction.UP, self.side());
        }
        var floor = ProjectileForecast.solve(shot(2, Kind.PEARL, Source.HOSTILE, 2), List.of(), SELF, player(0), ground, ALL);
        assertEquals(0, floor.path().get(3).distanceTo(floor.arrival().getHorizontalCenter()), 1e-8);
        assertEquals(1.8, floor.arrival().getLengthY(), 1e-8);
        assertEquals(Direction.UP, floor.side());
        assertNotEquals(floor.impact(), floor.arrival().getHorizontalCenter());
        assertFalse(floor.danger());
        var obstructed = ProjectileForecast.solve(shot(3, Kind.PEARL, Source.HOSTILE, 3),
                List.of(), SELF, player(0), ground, ALL);
        assertNotNull(obstructed.impact());
        assertNull(obstructed.arrival());
    }

    @Test
    void onlyAVisibleFloorImpactProvidesTheWholeStandingBox() {
        var pearl = shot(4, Kind.PEARL, Source.HOSTILE, 4);
        for (var side : Direction.values()) {
            var terrain = new Terrain() {
                public ProjectilePath.Hit block(Vec3d from, Vec3d to, int tick) {
                    return new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null, from.lerp(to, 0.5), tick + 0.5, side);
                }
                public Box standing(Launch launch, Vec3d from) {
                    assertEquals(Direction.UP, side);
                    return Box.of(from.add(0, 0.9, 0), 0.6, 1.8, 0.6);
                }
                public boolean clear(Vec3d from, Vec3d to) {
                    return to.y < 2;
                }
            };
            var result = ProjectileForecast.solve(pearl, List.of(), SELF, player(0), terrain, ALL);
            assertTrue(result.showsImpact());
            assertEquals(side, result.side());
            if (side == Direction.UP) assertEquals(1.8, result.arrival().getLengthY(), 1e-8);
            else assertNull(result.arrival());
        }
        var hidden = new Terrain() {
            public ProjectilePath.Hit block(Vec3d from, Vec3d to, int tick) {
                return new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null, from.lerp(to, 0.5), tick + 0.5, Direction.UP);
            }
            public boolean clear(Vec3d from, Vec3d to) { return false; }
        };
        var result = ProjectileForecast.solve(pearl, List.of(), SELF, player(0), hidden, ALL);
        assertNotNull(result.impact());
        assertEquals(result.impact(), result.path().getLast());
        assertFalse(result.showsImpact());
        assertNull(result.arrival());
        var clipped = ProjectileForecast.solve(pearl, List.of(), SELF, player(0),
                wall(1, ProjectilePath.Type.UNKNOWN), ALL);
        assertFalse(clipped.showsImpact());
        assertNull(clipped.arrival());
    }

    @Test
    void windBlastDiffersFromDirectHitsAndUnconfirmedSourcesDoNotAuthorizeDefense() {
        var wind = shot(2, Kind.WIND, Source.UNKNOWN, 1);
        var blast = ProjectileForecast.solve(wind, List.of(), SELF, player(0), wall(2, ProjectilePath.Type.BLOCK), ALL);
        assertEquals(Risk.BLAST, blast.risk());
        assertFalse(blast.credible());
        assertEquals(1.5, blast.impact().y);
        assertEquals(Source.UNKNOWN, ProjectileForecast.source(false, false, false));
        assertEquals(Source.SELF, ProjectileForecast.source(true, true, true));
        assertEquals(Source.TEAM, ProjectileForecast.source(false, true, true));
        assertTrue(ProjectileForecast.approaching(wind.origin(), wind.velocity(), Vec3d.ZERO));
        assertFalse(ProjectileForecast.approaching(wind.origin(), wind.velocity().negate(), Vec3d.ZERO));
    }

    @Test
    void ownersAndPassengersAreSkippedUntilTheLaunchClearsTheirVehicle() {
        var arrow = shot(1, Kind.ARROW, Source.HOSTILE, 0);
        var rider = new UUID(1, 3);
        var group = Set.of(OTHER, rider);
        var near = new ProjectilePath.Body(rider, Box.of(arrow.origin(), 0.8, 1.8, 0.8), Vec3d.ZERO, null);
        var mounted = new Launch(1, arrow.uuid(), Kind.ARROW, Source.HOSTILE, arrow.origin(),
                arrow.velocity(), 8, group, false, arrow.body(), 0);
        var first = ProjectileForecast.solve(mounted, List.of(near), SELF, player(0), OPEN, ALL);
        assertEquals(Risk.DIRECT, first.risk());
        var unmounted = ProjectileForecast.solve(arrow, List.of(near), SELF, player(0), OPEN, ALL);
        assertFalse(unmounted.danger());
        assertEquals(0, unmounted.time());
    }

    @Test
    void windRadiusAndWarningTailFollowFirstContactWithoutTracingInvisiblePaths() {
        int[] sight = {0};
        var terrain = new Terrain() {
            public ProjectilePath.Hit block(Vec3d from, Vec3d to, int t) {
                return t == 2 ? new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null,
                        new Vec3d(3, 1.5, 0), t + 1, Direction.WEST) : null;
            }
            public boolean clear(Vec3d from, Vec3d to) { sight[0]++; return true; }
        };
        var warn = new Options(false, false, false, true, false, false);
        var small = shot(1, Kind.WIND, Source.UNKNOWN, 3);
        assertNull(ProjectileForecast.solve(small, List.of(), SELF, player(0), terrain, warn));
        assertEquals(0, sight[0]);
        var breeze = shot(2, Kind.BREEZE, Source.HOSTILE, 3);
        var result = ProjectileForecast.solve(breeze, List.of(), SELF, player(0), terrain, warn);
        assertEquals(Risk.BLAST, result.risk());
        assertEquals(4, result.path().size());
        assertEquals(result.impact(), result.path().getLast());
        assertEquals(1, sight[0]);
    }

    @Test
    void losingThePlayerForecastPreservesKnownTerrainButCannotAuthorizeDefense() {
        var uncertain = new PlayerPath(player(0).at(0), (v, tick) -> new Vec3d(0.1, 0, 0), new PlayerPath.Terrain() {
            public Vec3d adjust(Box body, Vec3d step) { return step; }
            public boolean known(Box body) { return false; }
        });
        assertFalse(uncertain.at(1).reliable());
        var guard = new Options(false, false, false, false, true, false);
        for (var kind : List.of(Kind.ARROW, Kind.TRIDENT, Kind.WIND, Kind.BREEZE)) {
            var launch = shot(9, kind, Source.HOSTILE, 0);
            var ground = wall(3, ProjectilePath.Type.BLOCK);
            var result = ProjectileForecast.solve(launch, List.of(), SELF, uncertain, ground, ALL);
            assertEquals(5, result.path().size());
            assertEquals(3.5, result.time());
            assertEquals(result.impact(), result.path().getLast());
            assertEquals(Risk.NONE, result.risk());
            assertFalse(result.credible());
            assertNull(ProjectileForecast.solve(launch, List.of(), SELF, uncertain, ground, guard));
        }
    }

    @Test
    void repeatedDenseVolleyUsesOnePlayerPathAndClipsEveryImpact() {
        var obstacles = new ArrayList<ProjectilePath.Body>();
        var launches = new ArrayList<Launch>();
        for (int i = 0; i < 128; i++) {
            var box = Box.of(new Vec3d(5 + i % 8, 1, i / 8), 0.7, 1.8, 0.7);
            obstacles.add(new ProjectilePath.Body(new UUID(5, 30 + i), box, Vec3d.ZERO, null));
        }
        for (int i = 0; i < 16; i++) launches.add(shot(i, Kind.ARROW, Source.HOSTILE, i % 2));
        var times = new long[400];
        int[] calls = {0};
        Terrain sky = (a, b, tick) -> { calls[0]++; return null; };
        for (int i = -200; i < times.length; i++) {
            var shared = player(0);
            calls[0] = 0;
            int direct = 0;
            long start = System.nanoTime();
            for (var launch : launches) {
                var result = ProjectileForecast.solve(launch, obstacles, SELF, shared, sky, ALL);
                if (result.danger()) direct++;
            }
            if (i >= 0) times[i] = System.nanoTime() - start;
            assertEquals(8, direct);
        }
        Arrays.sort(times);
        System.out.printf("volley 16x128 blockQueries=%d median=%d p95=%d ns%n", calls[0], times[200], times[379]);
    }

    @Test
    void releasedShotsUseTheLocalTrailSettingAndNeverAuthorizeDefense() {
        var cfg = OneSwapConfig.defaults();
        cfg.threatAwareness = false;
        cfg.incomingPaths = cfg.dangerWarning = true;
        cfg.arrowGuide = true;
        cfg.projectileTrail = false;
        assertFalse(ProjectileForecast.options(cfg, true).tracks(Kind.ARROW, Source.SELF));
        cfg.projectileTrail = true;
        cfg.incomingPaths = cfg.dangerWarning = false;
        var own = ProjectileForecast.options(cfg, true);
        assertFalse(own.tracks(Kind.WIND, Source.SELF));
        assertFalse(own.tracks(Kind.PEARL, Source.SELF));
        for (var kind : List.of(Kind.ARROW, Kind.TRIDENT)) {
            assertTrue(own.tracks(kind, Source.SELF));
            assertFalse(own.tracks(kind, Source.TEAM));
            assertFalse(own.tracks(kind, Source.HOSTILE));
            assertFalse(ProjectileForecast.options(cfg, false).tracks(kind, Source.SELF));
            var returning = ProjectileForecast.solve(shot(3, kind, Source.SELF, 0), List.of(), SELF, player(0), OPEN, own);
            assertTrue(returning.launched());
            assertEquals(Risk.DIRECT, returning.risk());
            assertFalse(returning.showsImpact());
            assertFalse(returning.danger());
            assertFalse(returning.credible());
            var far = ProjectileForecast.solve(shot(4, kind, Source.SELF, 4), List.of(), SELF,
                    player(0), wall(55, ProjectilePath.Type.BLOCK), own);
            assertEquals(55.5, far.time());
            assertEquals(57, far.path().size());
        }
        cfg.arrowGuide = false;
        assertFalse(ProjectileForecast.options(cfg, true).tracks(Kind.TRIDENT, Source.SELF));
    }

    @Test
    void guardAloneUsesTheSameFirstContactWithoutRenderNodes() {
        var cfg = OneSwapConfig.defaults();
        assertTrue(ProjectileForecast.options(cfg, true).sense());
        cfg.threatAwareness = false;
        assertFalse(ProjectileForecast.options(cfg, true).active());
        cfg.smartOffhand = cfg.cheatsEnabled = true;
        var guard = ProjectileForecast.options(cfg, false);
        assertTrue(guard.guard());
        for (int id = 0; id < 5; id++) {
            var arrow = shot(id, Kind.ARROW, Source.HOSTILE, 0);
            var risk = ProjectileForecast.solve(arrow, List.of(), SELF, player(0), OPEN, guard);
            var drawn = ProjectileForecast.solve(arrow, List.of(), SELF, player(0), OPEN, ALL);
            assertTrue(risk.path().isEmpty());
            assertEquals(drawn.time(), risk.time());
            assertEquals(drawn.impact(), risk.impact());
            assertEquals(id, risk.id());
        }
        cfg.smartOffhand = false;
        cfg.dangerWarning = true;
        assertTrue(ProjectileForecast.options(cfg, true).warnings());
        assertFalse(ProjectileForecast.options(cfg, false).active());
    }
    private static final Options SENSE = new Options(false, false, false, false, false, true);

    @Test
    void noPathIsNeededForDirectRiskInterceptionOrACompletePass() {
        var arrow = shot(22, Kind.ARROW, Source.UNKNOWN, 0);
        var direct = ProjectileForecast.solve(arrow, List.of(), SELF, player(0), OPEN, SENSE);
        assertTrue(direct.path().isEmpty());
        assertFalse(direct.credible());
        assertEquals(Evidence.CONTACT, direct.evidence());
        assertEquals(Risk.DIRECT, direct.risk());
        assertEquals(ProjectileForecast.solve(arrow, List.of(), SELF, player(0), OPEN, ALL).time(), direct.time());
        var front = new ProjectilePath.Body(OTHER, Box.of(new Vec3d(0, 1, 6), 0.6, 2, 0.6), Vec3d.ZERO, null);
        var blocked = ProjectileForecast.solve(arrow, List.of(front), SELF, player(0), OPEN, SENSE);
        assertEquals(Evidence.CONTACT, blocked.evidence());
        assertFalse(blocked.threatensSelf());
        var dodged = ProjectileForecast.solve(arrow, List.of(), SELF, player(0.65), OPEN, SENSE);
        assertEquals(Evidence.CLEAR_PASS, dodged.evidence());
        assertFalse(dodged.threatensSelf());
        assertFalse(ProjectileForecast.passed(arrow.origin(), arrow.velocity(), player(0).at(0), Kind.ARROW));
        assertTrue(ProjectileForecast.passed(new Vec3d(0, 1, -1), arrow.velocity(), player(0).at(0), Kind.ARROW));
        assertFalse(ProjectileForecast.passed(new Vec3d(0, 1, -1), arrow.velocity(), player(0).at(0), Kind.BREEZE));
        var unknown = ProjectileForecast.solve(arrow, List.of(), SELF, player(0),
                wall(1, ProjectilePath.Type.UNKNOWN), SENSE);
        assertEquals(Evidence.UNKNOWN, unknown.evidence());
        var slow = new Launch(22, arrow.uuid(), Kind.WIND, arrow.source(), arrow.origin(),
                new Vec3d(0, 0, -0.1), 8, Set.of(), true, arrow.body(), 0);
        assertEquals(Evidence.UNKNOWN, ProjectileForecast.solve(slow, List.of(), SELF, player(0), OPEN, SENSE).evidence());
    }

    @Test
    void matchedVolleyConsumesOneAimButTracksSeparateShotsThroughDodgeAndUncertainty() {
        var history = new ShotHistory();
        var book = new ThreatAwareness();
        var archer = new ShotHistory.Key(OTHER, 2, Kind.ARROW, true);
        var a = shot(12, Kind.ARROW, Source.UNKNOWN, 0);
        var b = shot(13, Kind.ARROW, Source.UNKNOWN, 0);
        var third = shot(14, Kind.ARROW, Source.UNKNOWN, 0);
        var shooter = new ThreatSource(OTHER, 2, Identifier.ofVanilla("player"), "", null);
        book.signal(shooter, a.origin(), ThreatAwareness.Charge.UNKNOWN, 8);
        history.prepare(archer, a.origin(), a.velocity(), 8);
        var first = history.release(archer, a.uuid(), a.origin(), a.velocity(), 9);
        assertNull(history.release(archer, a.uuid(), a.origin(), a.velocity(), 10));
        var second = history.release(archer, b.uuid(), b.origin(), b.velocity(), 9);
        assertTrue(first.matched() && second.matched());
        assertEquals(first.volley(), second.volley());
        book.observe(a, null, first, 9, () -> shooter);
        assertTrue(book.snapshot(9).isEmpty());
        assertEquals(199, book.state(OTHER, 2, 9).bowTicks());
        var blocked = ProjectileForecast.solve(b, List.of(), SELF, player(0), wall(1, ProjectilePath.Type.BLOCK), SENSE);
        var hit = ProjectileForecast.solve(a, List.of(), SELF, player(0), OPEN, SENSE);
        book.observe(a, hit, history.recent(a.uuid()), 9, () -> null);
        book.observe(b, blocked, second, 9, () -> shooter);
        book.observe(third, ProjectileForecast.solve(third, List.of(), SELF, player(0),
                wall(1, ProjectilePath.Type.BLOCK), SENSE), null, 9, () -> null);
        var snapshot = book.flights(9);
        assertEquals(2, snapshot.size());
        assertTrue(snapshot.stream().allMatch(f -> f.source() == shooter));
        assertEquals(1, snapshot.stream().filter(f -> f.phase() == Phase.MISS).count());
        assertEquals(1, snapshot.stream().filter(f -> f.phase() == Phase.DIRECT).count());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        history.forget(OTHER);
        var dodge = ProjectileForecast.solve(a, List.of(), SELF, player(0.65), OPEN, SENSE);
        book.observe(a, dodge, null, 10, () -> fail("A tracked shot must retain the original shooter"));
        assertSame(shooter, book.flights(10).getFirst().source());
        assertEquals(Phase.MISS, book.flights(10).getFirst().phase());
        var unknown = ProjectileForecast.solve(a, List.of(), SELF, player(0), wall(1, ProjectilePath.Type.UNKNOWN), SENSE);
        book.observe(a, unknown, null, 11, () -> null);
        assertEquals(Phase.UNKNOWN, book.flights(11).getFirst().phase());
        book.observe(a, null, null, 12, () -> null);
        assertEquals(Phase.UNKNOWN, book.flights(12).getFirst().phase());
        book.observe(a, hit, null, 16, () -> null);
        assertEquals(Phase.DIRECT, book.flights(16).getFirst().phase());
        assertEquals(first.volley(), book.flights(16).getFirst().burst().volley());
        assertEquals(2, snapshot.size());
        assertFalse(book.contact(b.id(), a.uuid(), 16));
        assertTrue(book.contact(a.id(), a.uuid(), 16));
        book.observe(a, hit, null, 17, () -> null);
        book.unload(a.uuid(), a.id());
        assertEquals(Phase.RESOLVED, book.flights(17).getFirst().phase());
        assertTrue(book.flights(21).isEmpty());
    }

    @Test
    void directAndSplashRequireNoShooterAndDoNotBorrowSomeoneElsesRelease() {
        var book = new ThreatAwareness();
        var shooter = new ThreatSource(OTHER, 2, Identifier.ofVanilla("player"), "", null);
        book.signal(shooter, new Vec3d(0, 1, 9), ThreatAwareness.Charge.UNKNOWN, 5);
        var a = shot(1, Kind.WIND, Source.UNKNOWN, 1);
        var b = shot(2, Kind.TRIDENT, Source.UNKNOWN, 0);
        var splash = ProjectileForecast.solve(a, List.of(), SELF, player(0), wall(2, ProjectilePath.Type.BLOCK), SENSE);
        book.observe(a, splash, null, 6, () -> null);
        var direct = ProjectileForecast.solve(b, List.of(), SELF, player(0), OPEN, SENSE);
        book.observe(b, direct, null, 6, () -> null);
        assertEquals(1, book.snapshot(6).size());
        assertEquals(2, book.flights(6).size());
        assertTrue(book.flights(6).stream().allMatch(f -> f.burst() == null && f.source() == null));
        assertEquals(1, book.flights(6).stream().filter(f -> f.phase() == Phase.BLAST).count());
        assertFalse(book.block(6));
        book.unload(a.uuid(), a.id());
        assertFalse(book.tracking(a.uuid(), a.id()));
        assertTrue(book.block(8));
        assertEquals(Phase.RESOLVED, book.flights(8).getFirst().phase());
        assertFalse(book.block(8));
        var reuse = new Launch(b.id(), new UUID(3, 3), Kind.TRIDENT, Source.UNKNOWN, b.origin(),
                b.velocity(), 8, Set.of(), true, b.body(), 0);
        var live = ProjectileForecast.solve(reuse, List.of(), SELF, player(0), OPEN, SENSE);
        book.observe(reuse, live, null, 9, () -> null);
        assertTrue(book.tracking(reuse.uuid(), reuse.id()));
        assertFalse(book.contact(a.id(), reuse.uuid(), 9));
        book.unload(reuse.uuid(), reuse.id());
        assertFalse(book.tracking(reuse.uuid(), reuse.id()));
    }

    @Test
    void ambiguousBlockOrUnreliableMotionCannotManufactureASafePass() {
        var book = new ThreatAwareness();
        for (int id : List.of(1, 2)) {
            var arrow = shot(id, Kind.ARROW, Source.HOSTILE, 0);
            var direct = ProjectileForecast.solve(arrow, List.of(), SELF, player(0), OPEN, SENSE);
            book.observe(arrow, direct, null, 1, () -> null);
            var uncertain = new PlayerPath(player(0).at(0), (v, tick) -> new Vec3d(0.1, 0, 0), new PlayerPath.Terrain() {
                public Vec3d adjust(Box body, Vec3d step) { return step; }
                public boolean known(Box body) { return false; }
            });
            var clipped = ProjectileForecast.solve(arrow, List.of(), SELF, uncertain, wall(3, ProjectilePath.Type.BLOCK), SENSE);
            assertEquals(Evidence.UNKNOWN, clipped.evidence());
        }
        assertFalse(book.block(3));
    }

    @Test
    void allDisplayCombinationsPreserveCollisionAndGuardEligibility() {
        var cfg = OneSwapConfig.defaults();
        cfg.smartOffhand = cfg.smartShield = cfg.cheatsEnabled = true;
        for (int bits = 0; bits < 16; bits++) {
            cfg.threatAwareness = (bits & 1) != 0;
            cfg.dangerWarning = (bits & 2) != 0;
            cfg.incomingPaths = (bits & 4) != 0;
            cfg.incomingAim = (bits & 8) != 0;
            var options = ProjectileForecast.options(cfg, true);
            var history = new ShotHistory();
            assertEquals((bits & 9) != 0, history.begin(1, options.sense(), cfg.incomingAim, key -> true));
            var hidden = ProjectileForecast.options(cfg, false);
            assertTrue(hidden.guard());
            assertFalse(hidden.paths() || hidden.warnings() || hidden.sense());
            for (var source : List.of(Source.HOSTILE, Source.UNKNOWN)) {
                var launch = shot(1, Kind.ARROW, source, 0);
                assertEquals(source == Source.HOSTILE || (bits & 7) != 0, options.tracks(Kind.ARROW, source));
                if (!options.tracks(Kind.ARROW, source)) continue;
                var hit = ProjectileForecast.solve(launch, List.of(), SELF, player(0), OPEN, options);
                assertEquals(source == Source.HOSTILE, hit.credible());
                assertEquals(Risk.DIRECT, hit.risk());
                assertEquals((bits & 6) != 0, !hit.path().isEmpty());
                assertEquals(cfg.incomingPaths, hit.showPath(cfg));
                assertEquals(cfg.threatAwareness, options.sense());
                assertEquals(cfg.dangerWarning, options.warnings());
            }
        }
    }
    @Test
    void resumingWithAnExistingArrowPublishesLiveRiskWithoutReplayingItsRelease() {
        var a = shot(20, Kind.ARROW, Source.UNKNOWN, 0);
        var b = shot(21, Kind.ARROW, Source.UNKNOWN, 0);
        var key = new ShotHistory.Key(OTHER, 2, Kind.ARROW, true);
        var history = new ShotHistory();
        history.prepare(key, a.origin(), a.velocity(), 8);
        var release = history.release(key, a.uuid(), a.origin(), a.velocity(), 9);
        var book = new ThreatAwareness();
        var hit = ProjectileForecast.solve(a, List.of(), SELF, player(0), OPEN, SENSE);
        var source = new ThreatSource(OTHER, 2, Identifier.ofVanilla("skeleton"), "", null);
        book.observe(a, hit, release, 10, () -> source);
        assertSame(source, book.flights(10).getFirst().source());
        assertNull(book.flights(10).getFirst().burst());
        assertEquals(Phase.DIRECT, book.flights(10).getFirst().phase());
        book.observe(b, hit, null, 10, () -> null);
        assertFalse(book.tracking(b.uuid(), b.id()));
        book.observe(a, ProjectileForecast.solve(b, List.of(), SELF, player(0), OPEN, SENSE), null, 11, () -> null);
        assertEquals(Phase.UNKNOWN, book.flights(11).getFirst().phase());
        book.unload(a.uuid(), a.id());
        assertTrue(book.flights(11).isEmpty());
    }
}
