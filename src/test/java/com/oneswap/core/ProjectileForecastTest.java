package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ProjectileForecast.*;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileForecastTest {
    private static final UUID SELF = new UUID(1, 2);
    private static final UUID OTHER = new UUID(2, 3);
    private static final Terrain OPEN = (from, to, tick) -> null;
    private static final Options ALL = new Options(true, true, true, true);

    private static PlayerPath player(double speed) {
        var v = new Vec3d(speed, 0, 0);
        return new PlayerPath(new PlayerPath.Frame(new Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3),
                new Vec3d(0, 1.62, 0), v, v, true, true), (step, tick) -> step, (box, step) -> step);
    }

    private static Launch shot(int id, Kind kind, Source source, double x) {
        Vec3d origin = new Vec3d(x, 1.5, 9);
        return new Launch(id, new UUID(5, id), kind, source, origin, new Vec3d(0, 0, -3),
                8, source == Source.SELF ? SELF : OTHER, true, Box.of(origin, 0.25, 0.25, 0.25));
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
        assertNull(own.teleport());
        assertEquals(1.5 - 0.03 * 0.99F, own.path().get(1).y, 1e-8);
        var ground = new Terrain() {
            public ProjectilePath.Hit block(Vec3d from, Vec3d to, int t) { return wall.block(from, to, t); }
            public boolean landing(Vec3d from, Vec3d to) { return true; }
        };
        var floor = ProjectileForecast.solve(shot(1, Kind.PEARL, Source.SELF, 2), List.of(), SELF, player(0), ground, ALL);
        assertEquals(floor.path().get(3), floor.teleport());
        assertNotEquals(floor.impact(), floor.teleport());
        assertFalse(floor.danger());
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
    void guardAloneUsesTheSameFirstContactWithoutRenderNodes() {
        var cfg = OneSwapConfig.defaults();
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
}
