package com.oneswap.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ActionTimingTest {
    private final OneSwapConfig cfg = OneSwapConfig.defaults();

    @Test
    void disablingJitterUsesFixedValuesAndHonorsIndividualSwitches() {
        cfg.returnDelayMs = 15;
        cfg.spearReturnDelayMs = 20;
        cfg.utilityDelayMs = 35;
        cfg.jitterEnabled = false;
        assertEquals(15, ActionTiming.MACE.sampleMs(cfg));
        assertEquals(20, ActionTiming.SPEAR.sampleMs(cfg));
        assertEquals(35, ActionTiming.UTILITY.sampleMs(cfg));
        cfg.jitterEnabled = true;
        cfg.randomizeDelay = false;
        cfg.spearRandomizeDelay = false;
        assertEquals(15, ActionTiming.MACE.sampleMs(cfg));
        assertEquals(20, ActionTiming.SPEAR.sampleMs(cfg));
        assertEquals(0, ActionTiming.IMMEDIATE.sampleMs(cfg));
    }

    @Test
    void swapsReversedBoundsAndHandlesCorruptOrEqualEndpoints() {
        cfg.utilityMinDelayMs = 37;
        cfg.utilityMaxDelayMs = 13;
        cfg.minDelayMs = cfg.maxDelayMs = Integer.MAX_VALUE;
        cfg.spearMinDelayMs = cfg.spearMaxDelayMs = Integer.MIN_VALUE;
        for (int i = 0; i < 512; i++) {
            int sample = ActionTiming.UTILITY.sampleMs(cfg);
            assertTrue(sample >= 13 && sample <= 37);
            assertEquals(500, ActionTiming.MACE.sampleMs(cfg));
            assertEquals(0, ActionTiming.SPEAR.sampleMs(cfg));
        }
        cfg.utilityMinDelayMs = cfg.utilityMaxDelayMs = 50;
        assertEquals(50, ActionTiming.UTILITY.sampleMs(cfg));
    }
}
