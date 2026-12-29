package com.oneswap.config;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CombatModeTest {
    @Test
    void missingSwitchCannotOptAnExistingProfileIntoCheats() {
        OneSwapConfig cfg = new Gson().fromJson("""
                {"spearDirectionalLunge":true,"pearlCatch":true,"spearResetLungeCooldown":true}
                """, OneSwapConfig.class);
        assertNormal(cfg);
        assertTrue(cfg.maceSwap && cfg.spearSwap && cfg.windChargeThrow && cfg.pearlThrow && cfg.shieldSlam);
    }

    @Test
    void changingModesDoesNotDestroyFeaturePreferences() {
        OneSwapConfig cfg = OneSwapConfig.defaults();
        assertNormal(cfg);
        cfg.cheatsEnabled = true;
        assertTrue(cfg.autoSlam() && cfg.directionalLunge() && cfg.resetLungeCharge()
                && cfg.autoWindCharge() && cfg.autoPearlCatch());
        cfg.enabled = false;
        assertNormal(cfg);
        cfg.enabled = true;
        cfg.windChargeMode = WindChargeMode.MANUAL;
        cfg.spearDirectionalLunge = false;
        cfg.cheatsEnabled = false;
        assertNormal(cfg);
        cfg.cheatsEnabled = true;
        assertTrue(cfg.autoPearlCatch());
        assertFalse(cfg.autoWindCharge());
        assertFalse(cfg.directionalLunge());
    }

    @Test
    void displayDoesNotEnableActionsAndDisablingDisplayKeepsBasicSwaps() {
        OneSwapConfig cfg = OneSwapConfig.defaults();
        assertTrue(cfg.hudActive() && cfg.maceGuide && cfg.pearlGuide && cfg.arrowGuide && cfg.landingGuide && cfg.enemyMarks);
        cfg.landingMode = LandingMode.WATER_FIRST;
        cfg.autoTotem = true;
        assertNormal(cfg);
        cfg.hudEnabled = false;
        assertFalse(cfg.hudActive());
        assertTrue(cfg.maceSwap && cfg.spearSwap);
        cfg.cheatsEnabled = true;
        assertTrue(cfg.autoLanding() && cfg.autoRefill() && cfg.autoDiagonalPearl());
        cfg.hudEnabled = true;
        cfg.enabled = false;
        assertFalse(cfg.hudActive());
        assertNormal(cfg);
    }

    private static void assertNormal(OneSwapConfig cfg) {
        assertFalse(cfg.cheatsActive());
        assertFalse(cfg.directionalLunge());
        assertFalse(cfg.resetLungeCharge());
        assertFalse(cfg.autoSlam());
        assertFalse(cfg.autoWindCharge());
        assertFalse(cfg.autoPearlCatch());
        assertFalse(cfg.autoDiagonalPearl());
        assertFalse(cfg.autoLanding());
        assertFalse(cfg.autoRefill());
    }
}
