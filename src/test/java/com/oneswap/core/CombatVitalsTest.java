package com.oneswap.core;

import com.oneswap.core.CombatVitals.Damage;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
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
        assertEquals(6 * 0.8f, CombatVitals.meleeDamage(weapon, target, 6, 1, 0, 0).estimate(), 1e-6);
        assertEquals((6 * 0.4f + 8) * 0.8f, CombatVitals.meleeDamage(weapon, target, 6, 0.5f, 2, 0).estimate(), 1e-6);
        assertEquals((8 + 22) * 0.8f, CombatVitals.meleeDamage(weapon, target, 8, 1, 8, 0).estimate(), 1e-6);
        assertEquals(0, CombatVitals.meleeDamage(weapon, target, 0, 1, 9, 0).estimate());
        assertTrue(ItemStack.areEqual(before, weapon));
        assertNull(CombatVitals.of(21, 20, 0, new Damage(22, 22), true));
        var invalid = CombatVitals.of(5, 20, 0, new Damage(Float.NaN, 8), true);
        assertEquals(0, invalid.loss());
        assertFalse(invalid.lethal());
    }

    @Test
    void absorptionUnknownDefenseAndWeaponChangesUseFreshValues() {
        var bar = CombatVitals.of(6, 20, 3, new Damage(11, 8), true);
        assertEquals(9, bar.loss());
        assertFalse(bar.lethal());
        var full = CombatVitals.of(6, 20, 3, new Damage(10, 9), true);
        assertTrue(full.lethal());
        assertTrue(CombatVitals.of(6, 20, 3, new Damage(10, 9), true).lethal());
        assertFalse(CombatVitals.of(6, 20, 3.01f, new Damage(10, 9), true).lethal());
        var blocked = CombatVitals.of(6, 20, 0, new Damage(0, 0), false);
        assertFalse(blocked.lethal());
        assertEquals(0, blocked.loss());
        assertFalse(CombatVitals.of(5, 10, 0, new Damage(6, 5), false).lethal());
        assertNull(CombatVitals.of(Float.NaN, 10, 0, new Damage(0, 0), true));
        var armored = new MaceEvaluator.Target(20, 8, 20, 0.8f);
        assertTrue(MaceEvaluator.afterArmor(15, armored, 0) < MaceEvaluator.afterArmor(15, armored, 3));
    }

    @Test
    void invulnerabilityDamageProtectionAndRaisingAShieldAllSuppressDamage() {
        assertTrue(CombatVitals.exposed(true, false, ItemStack.EMPTY, 0, 10));
        assertFalse(CombatVitals.exposed(false, false, ItemStack.EMPTY, 0, 0));
        assertFalse(CombatVitals.exposed(true, true, ItemStack.EMPTY, 0, 0));
        assertFalse(CombatVitals.exposed(true, false, new ItemStack(Items.SHIELD), 0, 0));
        assertFalse(CombatVitals.exposed(true, false, ItemStack.EMPTY, 1, 0));
        assertFalse(CombatVitals.exposed(true, false, ItemStack.EMPTY, 0, 11));
    }

    @Test
    void meleeRequiresAnExecutableWeaponAndUsesOnlyPresentSmashDamage() {
        var target = new MaceEvaluator.Target(0, 0, 9, 1);
        for (var item : List.of(Items.DIAMOND_SWORD, Items.DIAMOND_AXE, Items.MACE)) {
            var weapon = new ItemStack(item);
            assertEquals(7, CombatVitals.meleeDamage(weapon, target, 7, 1, 0, 0).lower());
            assertEquals(9, CombatVitals.meleeDamage(weapon, target, 7, 1, 0, 2).lower());
            assertEquals(0, CombatVitals.meleeDamage(weapon, target, 7, 0.9f, 0, 0).lower());
        }
        var swap = CombatVitals.meleeDamage(new ItemStack(Items.MACE), target, 7, 1, 2, 0);
        assertEquals(15, swap.lower());
        var failed = CombatVitals.meleeDamage(ItemStack.EMPTY, target, 7, 1, 2, 0);
        assertEquals(Damage.NONE, failed);
        assertFalse(CombatVitals.of(1, 10, 0, failed, true).lethal());
        assertFalse(CombatVitals.knownEquipment(new ItemStack(Items.TOTEM_OF_UNDYING), EquipmentSlot.OFFHAND));
        assertFalse(CombatVitals.knownEquipment(new ItemStack(Items.TOTEM_OF_UNDYING), EquipmentSlot.MAINHAND));
        assertFalse(CombatVitals.knownEquipment(new ItemStack(Items.WOLF_ARMOR), EquipmentSlot.BODY));
        assertTrue(CombatVitals.knownEquipment(ItemStack.EMPTY, EquipmentSlot.CHEST));
    }

    @Test
    void onlyTheFirstBodyCanReceiveTheNoncriticalProjectileLowerBound() {
        var bow = new RangedShot(RangedShot.Weapon.BOW, 20, 0, Vec3d.ZERO, Vec3d.ZERO);
        var target = new MaceEvaluator.Target(0, 0, 6, 1);
        var hit = CombatVitals.projectileDamage(bow, 3, target, true);
        assertEquals(8, hit.estimate());
        assertEquals(6, hit.lower());
        assertTrue(CombatVitals.of(6, 20, 0, hit, true).lethal());
        assertFalse(CombatVitals.of(6, 20, 1, hit, true).lethal());
        assertEquals(0, CombatVitals.projectileDamage(bow, 3, target, false).lower());
        var rear = UUID.randomUUID();
        var front = UUID.randomUUID();
        for (var body : List.of(rear, front)) {
            var first = new ProjectilePath.Hit(ProjectilePath.Type.ENTITY, body, Vec3d.ZERO, 2);
            var trace = new ProjectilePath.Trace(first, List.of(), Map.of(), 3);
            assertEquals(body == rear, CombatVitals.firstHit(trace, rear));
        }
        var wall = new ProjectilePath.Hit(ProjectilePath.Type.BLOCK, null, Vec3d.ZERO, 1);
        assertFalse(CombatVitals.firstHit(new ProjectilePath.Trace(wall, List.of(), Map.of(), 3), rear));
        assertFalse(CombatVitals.firstHit(ProjectilePath.Trace.EMPTY, rear));
    }
}
