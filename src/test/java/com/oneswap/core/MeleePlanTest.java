package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import org.junit.jupiter.api.Test;

import static com.oneswap.core.MeleePlan.Action.AXE;
import static com.oneswap.core.MeleePlan.Action.MACE;
import static org.junit.jupiter.api.Assertions.*;

class MeleePlanTest {
    private final OneSwapConfig cfg = OneSwapConfig.defaults();

    @Test
    void swordAndAxeEligibilityRemainIndependentOfCheatsAndEachOther() {
        for (boolean cheats : new boolean[] {false, true}) {
            cfg.cheatsEnabled = cheats;
            for (boolean sword : new boolean[] {false, true}) {
                for (boolean axe : new boolean[] {false, true}) {
                    cfg.swordToMace = sword;
                    cfg.axeToMace = axe;
                    assertEquals(sword, MeleePlan.allowsMace(WeaponKind.SWORD, cfg));
                    assertEquals(axe, MeleePlan.allowsMace(WeaponKind.AXE, cfg));
                    assertFalse(MeleePlan.allowsMace(WeaponKind.SPEAR, cfg));
                    assertFalse(MeleePlan.allowsMace(WeaponKind.MACE, cfg));
                }
            }
        }
        cfg.maceSwap = false;
        assertFalse(MeleePlan.allowsMace(WeaponKind.SWORD, cfg));
        assertFalse(MeleePlan.allowsMace(WeaponKind.AXE, cfg));
    }

    @Test
    void maceReturnUsesTheSourcePreferenceButShieldBreakingAlwaysReturns() {
        var sword = new MeleePlan(MACE, null, 0, WeaponKind.SWORD, 3, -1);
        var axe = new MeleePlan(MACE, null, 0, WeaponKind.AXE, 3, -1);
        var shield = new MeleePlan(AXE, null, 0, WeaponKind.MACE, 3, -1);
        for (boolean toSword : new boolean[] {false, true}) {
            for (boolean toAxe : new boolean[] {false, true}) {
                cfg.maceToSword = toSword;
                cfg.maceToAxe = toAxe;
                assertEquals(toSword, sword.returnsToSource(cfg));
                assertEquals(toAxe, axe.returnsToSource(cfg));
                assertTrue(shield.returnsToSource(cfg));
            }
        }
    }

    @Test
    void higherTierWinsAndEqualDamageDoesNotDisplaceTheFirstSlot() {
        var first = new MaceEvaluator.Candidate(2, 1, 12);
        assertTrue(first.outranks(null));
        assertTrue(new MaceEvaluator.Candidate(3, 2, 10).outranks(first));
        assertTrue(new MaceEvaluator.Candidate(4, 1, 13).outranks(first));
        assertFalse(new MaceEvaluator.Candidate(5, 1, 12).outranks(first));
        assertFalse(new MaceEvaluator.Candidate(6, 0, 22).outranks(first));
        var target = new MaceEvaluator.Target(0, 0, 8, 0.5F);
        assertFalse(target.lethal(15.9F));
        assertTrue(target.lethal(16));
    }
}
