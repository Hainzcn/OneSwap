package com.oneswap.core;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CombatVitalsTest {
    @BeforeAll
    static void registries() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    @Test
    void cooldownAffectsOnlyTheObservedAttackAttributeAndNeverMutatesTheMace() {
        var weapon = new ItemStack(Items.MACE);
        var before = weapon.copy();
        var target = new MaceEvaluator.Target(0, 0, 30, 0.8f);
        assertEquals(6 * 0.8f, CombatVitals.maceDamage(weapon, target, 6, 1, 0), 1e-6);
        assertEquals((6 * 0.4f + 8) * 0.8f, CombatVitals.maceDamage(weapon, target, 6, 0.5f, 2), 1e-6);
        assertEquals((8 + 22) * 0.8f, CombatVitals.maceDamage(weapon, target, 8, 1, 8), 1e-6);
        assertEquals(0, CombatVitals.maceDamage(weapon, target, 0, 1, 9));
        assertTrue(ItemStack.areEqual(before, weapon));
        assertNull(CombatVitals.of(21, 20, 0, 22, 22, 1, true, 1, null));
        var invalid = CombatVitals.of(5, 20, 0, Float.NaN, 8, 1, true, 1, null);
        assertEquals(0, invalid.loss());
        assertFalse(invalid.lethal());
    }

    @Test
    void absorptionUnknownDefenseAndWeaponChangesUseFreshValues() {
        var bar = CombatVitals.of(6, 20, 3, 11, 8, 0.1f, true, 10, null);
        assertEquals(9, bar.loss());
        assertFalse(bar.lethal());
        var full = CombatVitals.of(6, 20, 3, 10, 9, 1, true, 11, bar);
        assertTrue(full.lethal());
        assertEquals(16, full.flashUntil());
        assertEquals(16, CombatVitals.of(6, 20, 3, 10, 9, 1, true, 16, full).flashUntil());
        var blocked = CombatVitals.of(6, 20, 0, 0, 0, 0.2f, false, 17, full);
        assertFalse(blocked.lethal());
        assertEquals(0.2f, blocked.cooldown());
        assertEquals(0, blocked.loss());
        assertFalse(CombatVitals.of(5, 10, 0, 6, 5, 1, false, 22, null).lethal());
        assertNull(CombatVitals.of(Float.NaN, 10, 0, 0, 0, 1, true, 0, null));
        var armored = new MaceEvaluator.Target(20, 8, 20, 0.8f);
        assertTrue(MaceEvaluator.afterArmor(15, armored, 0) < MaceEvaluator.afterArmor(15, armored, 3));
    }

    @Test
    void lastFeasibleFoldMustLeaveAnAirborneAttackTickAndClearLineOfSight() {
        var feet = new Vec3d[91];
        Arrays.fill(feet, Vec3d.ZERO);
        Box box = new Box(-0.4, 0, -0.4, 0.4, 1.8, 0.4);
        var target = new TargetTrack.Forecast(null, t -> feet[t], 0.8, 1.8, false);
        var id = new UUID(3, 2);
        var reached = new DiveForecast.Branch(new MaceReach(List.of(new Vec3d(0, 4, 0)), 3, -1), null, null);
        var tooHigh = new DiveForecast.Branch(new MaceReach(List.of(new Vec3d(0, 7, 0)), 3, -1), null, null);
        var option = DiveForecast.latest(id, 6, box, target, 6, t -> t > 4 ? tooHigh : reached, (a, b) -> true);
        assertEquals(4, option.detachIn());
        assertEquals(5, option.enter());
        assertNull(DiveForecast.latest(id, 6, box, target, 6, t -> reached, (a, b) -> false));
        assertNull(DiveForecast.latest(id, 6, box, target, 0, t -> null, (a, b) -> true));
        Arrays.setAll(feet, t -> new Vec3d(t, 0, 0));
        var moving = DiveForecast.latest(id, 6, box, target, 6, t -> reached, (a, b) -> true);
        assertTrue(moving.detachIn() < 4);
    }
}
