package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import org.junit.jupiter.api.Test;

import static com.oneswap.core.ThrowController.Input.*;
import static com.oneswap.core.ThrowController.choose;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ThrowControllerTest {
    private final OneSwapConfig cfg = OneSwapConfig.defaults();

    @Test
    void vanillaUseAndDirectKeysPreemptCombos() {
        cfg.cheatsEnabled = true;
        assertEquals(MANUAL, choose(cfg, true, true, true, true, true));
        assertEquals(WIND, choose(cfg, false, true, true, true, true));
        cfg.windChargeThrow = false;
        assertEquals(PEARL, choose(cfg, false, true, true, true, true));
        cfg.pearlThrow = false;
        assertEquals(DIAGONAL, choose(cfg, false, true, true, true, true));
        cfg.diagonalPearl = false;
        assertEquals(VERTICAL, choose(cfg, false, true, true, true, true));
    }

    @Test
    void normalModeCanOnlyPreviewAndDisabledKeysDoNotSuppressOtherActions() {
        assertEquals(PREVIEW, choose(cfg, false, false, false, true, true));
        cfg.pearlGuide = false;
        assertEquals(CONTINUE, choose(cfg, false, false, false, true, true));
        cfg.cheatsEnabled = true;
        assertEquals(DIAGONAL, choose(cfg, false, false, false, true, true));
        cfg.enabled = false;
        assertEquals(MANUAL, choose(cfg, false, true, true, true, true));
    }
}
