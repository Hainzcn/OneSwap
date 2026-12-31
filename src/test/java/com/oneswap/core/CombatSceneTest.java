package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.CombatScene.Glyph;
import com.oneswap.core.ThreatAwareness.Charge;
import com.oneswap.core.ThreatAwareness.State;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CombatSceneTest {
    private static final UUID FIRST = new UUID(0, 1), SECOND = new UUID(0, 2);
    private static final Vec3d LOOK = new Vec3d(0, 0, 1);

    @Test
    void onlyUniqueLossIsAttributedWithOneTickOfGrace() {
        var ledger = new DamageLedger();
        var attacker = new DamageLedger.Source(FIRST, false);
        var other = new DamageLedger.Source(SECOND, true);
        ledger.sample(1, 20, 6, false);
        ledger.accept(attacker);
        ledger.sample(2, 20, 6, false);
        assertFalse(ledger.attackedBy(FIRST));
        ledger.sample(3, 20, 3, false);
        assertTrue(ledger.attackedBy(FIRST));
        ledger.accept(attacker);
        ledger.sample(4, 20, 1, false);
        ledger.sample(103, 20, 1, true);
        assertTrue(ledger.attackedBy(FIRST));
        ledger.accept(attacker);
        ledger.accept(other);
        ledger.sample(104, 12, 0, true);
        assertFalse(ledger.attackedBy(FIRST));
        assertFalse(ledger.hostile(SECOND));
        ledger.accept(null);
        ledger.accept(other);
        ledger.sample(105, 6, 0, true);
        assertFalse(ledger.hostile(SECOND));
        ledger.accept(other);
        ledger.sample(106, 6, 0, true);
        ledger.sample(107, 6, 0, true);
        ledger.sample(108, 0, 0, true);
        assertFalse(ledger.hostile(SECOND));
    }

    @Test
    void disablingAutomaticTrackingDoesNotEraseManualMarks() {
        var ledger = new DamageLedger();
        var manual = new EnemyMarks.Book();
        var player = new DamageLedger.Source(FIRST, true);
        ledger.sample(1, 20, 0, true);
        ledger.accept(player);
        ledger.sample(2, 15, 0, true);
        assertFalse(ledger.hostile(FIRST));
        ledger.accept(player);
        ledger.sample(3, 14, 0, true);
        assertTrue(ledger.hostile(FIRST));
        assertFalse(ledger.attackedBy(FIRST));
        manual.press(FIRST, 0);
        manual.press(FIRST, 1);
        ledger.sample(4, 14, 0, false);
        assertFalse(ledger.hostile(FIRST));
        assertTrue(manual.contains(FIRST));
        ledger.accept(player);
        ledger.sample(5, 8, 0, true);
        manual.press(FIRST, 2);
        manual.press(FIRST, 3);
        assertTrue(ledger.hostile(FIRST));
        assertFalse(manual.contains(FIRST));
        ledger.clear();
        assertFalse(ledger.hostile(FIRST));
    }

    @Test
    void angleUsesNearestEdgeInsteadOfCenter() {
        assertEquals(0, Targeting.angle(Vec3d.ZERO, LOOK, new Box(-1, -1, 3, 1, 1, 6)));
        double expected = Math.toDegrees(Math.atan2(1, 6));
        assertEquals(expected, Targeting.angle(Vec3d.ZERO, LOOK, new Box(1, -2, 3, 3, 1, 6)), 1e-6);
        assertEquals(180 - Math.toDegrees(Math.atan2(Math.sqrt(2), 3)),
                Targeting.angle(Vec3d.ZERO, LOOK, new Box(-1, -1, -6, 1, 1, -3)), 1e-6);
    }

    @Test
    void budgetDropsQuicklyAndRecoversGradually() {
        var budget = new HudBudget();
        assertEquals(48, budget.ordinary());
        assertEquals(3, budget.secondary(3));
        for (int t = 0; t < 5; t++) budget.record(4_000_000);
        assertFalse(budget.lines());
        assertEquals(1, budget.secondary(3));
        for (int t = 0; t < 10; t++) budget.record(4_000_000);
        assertEquals(0, budget.secondary(3));
        assertEquals(24, budget.ordinary());
        for (int t = 0; t < 59; t++) budget.record(1_000_000);
        assertEquals(0, budget.secondary(3));
        for (int t = 0; t < 121; t++) budget.record(1_000_000);
        assertEquals(3, budget.secondary(3));
        assertTrue(budget.lines());
    }

    @Test
    void framePressureIsAveragedPerTickAndOnlyTrimsOptionalPaths() {
        for (int frames : new int[] {1, 3, 8}) {
            var budget = new HudBudget();
            for (int tick = 0; tick < 15; tick++) {
                for (int f = 0; f < frames; f++) {
                    budget.world(400_000);
                    budget.world(600_000);
                    budget.frame(1_000_000);
                }
                budget.record(100_000);
            }
            assertEquals(3, budget.fullPaths());
            assertEquals(0, budget.secondary(7));
            for (int tick = 0; tick < 180; tick++) {
                budget.frame(200_000);
                budget.record(100_000);
            }
            assertEquals(Integer.MAX_VALUE, budget.fullPaths());
        }
    }

    @Test
    void earlierMovingBodyWinsUnlessBlockIsFirst() {
        Vec3d end = LOOK.multiply(3);
        var rear = ProjectilePath.nearer(null, Vec3d.ZERO, end, 5, SECOND,
                new Box(-0.5, -1, 2, 0.5, 1, 3), Vec3d.ZERO);
        var front = new Box(0.5, -1, 1, 1.5, 1, 2);
        assertSame(rear, ProjectilePath.nearer(rear, Vec3d.ZERO, end, 5, FIRST, front, Vec3d.ZERO));
        var moving = ProjectilePath.nearer(rear, Vec3d.ZERO, end, 5, FIRST, front, new Vec3d(-1, 0, 0));
        assertEquals(FIRST, moving.entity());
        assertEquals(5.5, moving.time());
        assertEquals(1.5, moving.position().z);
        var wall = new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null, LOOK, 5.333);
        assertSame(wall, ProjectilePath.nearer(wall, Vec3d.ZERO, end, 5, FIRST, front, new Vec3d(-1, 0, 0)));
    }

    @Test
    void manyTargetsShareOneFallAndBlockedWindowsNeverOpen() {
        var calls = new AtomicInteger();
        var eyes = MaceReachTest.fall(new Vec3d(0, 10, 0), new Vec3d(0, -1, 0), (v, tick) -> v, 10, (v, off) -> {
            calls.incrementAndGet();
            return v;
        });
        var reach = new MaceReach(eyes, 3, -1);
        for (int n = 0; n < 64; n++) {
            int i = n % 8;
            var box = new Box(-0.5, i, -0.5, 0.5, i + 1, 0.5);
            double enter = reach.window(box, t -> Vec3d.ZERO, (a, b) -> true).enter();
            if (i > 6) assertEquals(0, enter);
            else assertTrue(enter > 6 - i && enter < 6 - i + 0.001);
            assertNull(reach.window(box, t -> Vec3d.ZERO, (a, b) -> false));
        }
        assertEquals(10, calls.get());
    }

    private CombatScene.Mark player(boolean visible, boolean full) {
        return CombatScene.compose(1, FIRST, TargetScan.Kind.FRIEND, State.RED, true, visible,
                new CombatScene.Details(full, false, false, false, null, null, false, null, null));
    }

    private CombatScene.Mark combined(State state, boolean visible, boolean melee) {
        var timing = melee ? new MaceWindow.Timing(0, 2, 4, false, true, false, 0) : null;
        return CombatScene.compose(1, FIRST, state.bowTicks() > 0 ? TargetScan.Kind.FRIEND : TargetScan.Kind.MONSTER,
                state, state.bowTicks() > 0, visible, new CombatScene.Details(true, true, true, true, LOOK, timing, melee,
                melee ? AimAssist.Mode.SMASH : null, new CombatVitals(3, 20, 0, 3, true)));
    }

    @Test
    void alertWinsOverLethalAndChargeSharesTheFrameWithAWhiteOrCutoutCross() {
        for (boolean red : new boolean[]{false, true}) {
            var archer = combined(new State(red, 200, null), true, false);
            assertEquals(Glyph.ALERT, archer.style().glyph());
            assertEquals(red ? 0xFF425A : 0xFFD65A, archer.style().rgb());
            var remembered = combined(new State(red, 199, null), true, false);
            assertEquals(Glyph.CROSS, remembered.style().glyph());
            assertEquals(archer.style().rgb(), remembered.style().rgb());
            var unknown = combined(new State(red, 0, Charge.UNKNOWN), true, false);
            assertEquals(Glyph.ALERT, unknown.style().glyph());
            assertNull(unknown.style().fill());
            for (float progress : new float[]{0, 0.5f, 0.99f, 1}) {
                var state = new State(red, 0, Charge.at(0, progress));
                var mob = combined(state, true, false);
                assertEquals(progress == 1 ? Glyph.CUTOUT : Glyph.CROSS, mob.style().glyph());
                assertEquals(progress, mob.style().fill().to());
                assertEquals(7, mob.style().size());
                assertEquals(red ? 0xFF425A : 0xFFD65A, mob.style().rgb());
            }
        }
        var smash = combined(State.RED, true, true);
        assertEquals(9, smash.style().size());
        assertEquals(Glyph.CROSS, smash.style().glyph());
        assertEquals(0xFF60FF87, smash.style().tip());
        assertNotNull(smash.details().timing());
        assertNull(smash.details().predicted());
    }

    @Test
    void visibleLockUsesIdentityTipAndNeverGrantsRedOrThreatPermissions() {
        for (var kind : TargetScan.Kind.values()) {
            var details = new CombatScene.Details(false, false, false, false, LOOK, null, true, null, null);
            var locked = CombatScene.compose(1, FIRST, kind, State.NONE, false, true, details);
            assertEquals(kind == TargetScan.Kind.MONSTER ? 0xFFFF425A : 0xFFFFD65A, locked.style().tip());
            assertFalse(locked.red());
            assertFalse(locked.state().warned());
            assertEquals(7, locked.style().size());
            var hidden = CombatScene.compose(1, FIRST, kind, State.NONE, false, false, details);
            assertFalse(hidden.shown(OneSwapConfig.defaults()));
            var warning = new State(false, 0, Charge.at(0, 0.5f));
            var aiming = CombatScene.compose(1, FIRST, kind, warning, false, true, details);
            assertEquals(locked.style().tip(), aiming.style().tip());
            assertEquals(0xFFD65A, aiming.style().rgb());
        }
    }

    @Test
    void obscuredMarkersDiscardEveryInteractionAndOnlyRetainCurrentPlayerAlerts() {
        var cfg = OneSwapConfig.defaults();
        cfg.cheatsEnabled = true;
        for (boolean walls : new boolean[]{true, false}) {
            cfg.redThroughWalls = walls;
            for (var state : List.of(new State(true, 200, null), new State(true, 1, null),
                    State.RED, new State(true, 0, Charge.at(0, 0.9f)), new State(true, 0, Charge.UNKNOWN))) {
                var mark = combined(state, false, true);
                assertEquals(walls || state.bowTicks() > 0, mark.shown(cfg));
                assertEquals(state.bowTicks() == 200 ? Glyph.ALERT : Glyph.NONE, mark.style().glyph());
                assertEquals(state.bowTicks() == 200 ? 7 : 5, mark.style().size());
                assertNull(mark.details().vitals());
                assertNull(mark.style().fill());
                assertNull(mark.details().predicted());
                assertNull(mark.details().timing());
                assertNull(mark.details().assist());
                assertFalse(mark.details().hover() || mark.details().locked() || mark.details().recent() || mark.details().primary());
                assertEquals(0, mark.style().tip());
                assertEquals(walls && mark.player() ? 0xFFFF425A : 123, CombatScene.color(cfg, mark, true, 123));
            }
        }
    }

    @Test
    void bowMemoryPassesThroughWallsWithoutGrantingAnOutline() {
        var cfg = OneSwapConfig.defaults();
        var hidden = combined(new State(false, 100, null), false, false);
        int vanilla = 0xFF123456;
        for (int mask = 0; mask < 32; mask++) {
            cfg.enabled = (mask & 1) != 0;
            cfg.hudEnabled = (mask & 2) != 0;
            cfg.threatAwareness = (mask & 4) != 0;
            cfg.cheatsEnabled = (mask & 8) != 0;
            cfg.redThroughWalls = (mask & 16) != 0;
            assertEquals((mask & 7) == 7, hidden.shown(cfg));
            assertEquals(vanilla, CombatScene.color(cfg, hidden, false, vanilla));
            assertFalse(MarkerPolicy.displayed(cfg, State.NONE, false));
            assertFalse(MarkerPolicy.displayed(cfg, new State(false, 0, Charge.UNKNOWN), false));
        }
    }

    @Test
    void throughWallsIsOptInAndGreenRequiresFullVisibility() {
        var cfg = OneSwapConfig.defaults();
        assertFalse(cfg.redThroughWalls);
        var hidden = player(false, false);
        int vanilla = 0xFFFF00CC;
        for (int mask = 0; mask < 16; mask++) {
            cfg.enabled = (mask & 1) != 0;
            cfg.hudEnabled = (mask & 2) != 0;
            cfg.cheatsEnabled = (mask & 4) != 0;
            cfg.redThroughWalls = (mask & 8) != 0;
            assertEquals(mask == 15, hidden.shown(cfg));
            assertEquals(mask == 15 ? 0xFFFF425A : vanilla, CombatScene.color(cfg, hidden, false, vanilla));
        }
        cfg.cheatsEnabled = false;
        assertEquals(vanilla, CombatScene.color(cfg, hidden, false, vanilla));
        assertEquals(vanilla, CombatScene.color(cfg, player(true, false), false, vanilla));
        assertEquals(0xFF60FF87, CombatScene.color(cfg, player(true, true), true, vanilla));
        assertEquals(0xFFFF425A, CombatScene.color(cfg, player(true, true), false, vanilla));
        assertEquals(0xFF60FF87, CombatScene.color(cfg, null, true, vanilla));
    }
}
