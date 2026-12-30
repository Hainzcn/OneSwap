package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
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

    private TargetScan.Candidate mob(UUID id, double angle, boolean red, boolean hovered, boolean visible) {
        return new TargetScan.Candidate(id, null, TargetScan.Kind.MONSTER, true, false, red, 10,
                angle, visible, hovered, false);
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
    void crossingHysteresisDirectFocusAndLossOfSight() {
        var focus = new AimFocus();
        var a = mob(FIRST, 20, false, false, true);
        var b = mob(SECOND, 10, true, false, true);
        assertSame(a, focus.select(List.of(a), Vec3d.ZERO, LOOK, null));
        for (int i = 0; i < 2; i++) {
            assertSame(a, focus.select(List.of(b, a), Vec3d.ZERO, LOOK, null));
        }
        assertSame(b, focus.select(List.of(a, b), Vec3d.ZERO, LOOK, null));
        var friendly = new TargetScan.Candidate(FIRST, null, TargetScan.Kind.FRIEND, true, false, false,
                10, 0, true, true, false);
        assertSame(friendly, focus.select(List.of(b, friendly), Vec3d.ZERO, LOOK, null));
        assertEquals(FIRST, focus.select(List.of(mob(FIRST, 26, false, false, true)), Vec3d.ZERO, LOOK, null).id());
        assertNull(focus.select(List.of(mob(FIRST, 0, true, false, false)), Vec3d.ZERO, LOOK, null));
        assertNull(focus.current());
        assertNull(focus.select(List.of(mob(FIRST, 23, false, false, true)), Vec3d.ZERO, LOOK, null));
    }

    @Test
    void crowdSelectionIsBoundedAndDoesNotRotate() {
        for (int count : new int[] {10, 50, 100, 200}) {
            var targets = new ArrayList<TargetScan.Candidate>();
            for (int i = 1; i <= count; i++) targets.add(mob(new UUID(0, i), i * 0.1, i % 2 == 0, i == 1, true));
            var focus = new AimFocus();
            var active = new SecondaryAim();
            assertEquals(FIRST, focus.select(targets, Vec3d.ZERO, LOOK, null).id());
            for (int limit : new int[] {0, 3, 7}) {
                var selected = focus.secondary(targets, active, limit);
                assertEquals(limit, selected.size());
                assertTrue(selected.stream().noneMatch(a -> a.id().equals(FIRST)));
                assertEquals(selected, focus.secondary(targets.reversed(), active, limit));
                if (limit > 0) assertEquals(SECOND, selected.getFirst().id());
            }
        }
    }

    @Test
    void budgetDropsQuicklyAndRecoversGradually() {
        var budget = new HudBudget();
        assertEquals(48, budget.ordinary());
        assertEquals(3, budget.secondary());
        for (int t = 0; t < 5; t++) budget.record(4_000_000);
        assertFalse(budget.lines());
        assertEquals(1, budget.secondary());
        for (int t = 0; t < 10; t++) budget.record(4_000_000);
        assertEquals(0, budget.secondary());
        assertEquals(24, budget.ordinary());
        for (int t = 0; t < 59; t++) budget.record(1_000_000);
        assertEquals(0, budget.secondary());
        for (int t = 0; t < 121; t++) budget.record(1_000_000);
        assertEquals(3, budget.secondary());
        assertTrue(budget.lines());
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
    void eightTargetsShareOneFallAndBlockedWindowsNeverOpen() {
        var calls = new AtomicInteger();
        var eyes = MaceWindow.fall(new Vec3d(0, 10, 0), new Vec3d(0, -1, 0), 0, true, (v, off) -> {
            calls.incrementAndGet();
            return v;
        });
        for (int i = 0; i < 8; i++) {
            var box = new Box(-0.5, i, -0.5, 0.5, i + 1, 0.5);
            assertEquals(Math.max(0, 6 - i), MaceWindow.arrival(eyes, 3, box, Vec3d.ZERO, (a, b) -> true));
            assertTrue(Double.isInfinite(MaceWindow.arrival(eyes, 3, box, Vec3d.ZERO, (a, b) -> false)));
        }
        assertEquals(10, calls.get());
    }

    private CombatScene.Mark player(boolean visible, boolean full) {
        return new CombatScene.Mark(1, FIRST, 0xFF425A, true, true, visible, full,
                false, false, null, null, null);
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
