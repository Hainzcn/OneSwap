package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import org.junit.jupiter.api.Test;

import static com.oneswap.core.TotemRefill.HandState.*;
import static com.oneswap.core.TotemRefill.Step.*;
import static org.junit.jupiter.api.Assertions.*;

class TotemRefillTest {
    @Test
    void waitsForSlotSyncAndDelayButPreservesNewOffhand() {
        var request = new TotemRefill.Request(100);
        assertEquals(WAIT, request.advance(20, TOTEM, false));
        assertEquals(WAIT, request.advance(50, EMPTY, false));
        assertEquals(DONE, request.advance(90, TOTEM, false));
        assertEquals(OCCUPIED, new TotemRefill.Request(0).advance(100, OTHER, false));
        assertEquals(OCCUPIED, TotemRefill.Request.manual(TOTEM));
        assertEquals(REFILL, TotemRefill.Request.manual(EMPTY));
    }

    @Test
    void neverSwapsWhileOtherOperationsOwnTheOffhand() {
        var request = new TotemRefill.Request(100);
        assertEquals(WAIT, request.advance(99, EMPTY, false));
        assertEquals(WAIT, request.advance(100, EMPTY, true));
        assertEquals(WAIT, request.advance(110, OTHER, true));
        assertEquals(REFILL, request.advance(120, EMPTY, false));
        var blocked = new TotemRefill.Request(0);
        for (int i = 0; i < 20; i++) {
            assertEquals(WAIT, blocked.advance(i, EMPTY, true));
        }
        assertEquals(EXPIRED, blocked.advance(21, EMPTY, false));
    }

    @Test
    void automationRequiresAnExplicitOptIn() {
        OneSwapConfig cfg = OneSwapConfig.defaults();
        assertFalse(cfg.autoRefill());
        cfg.autoTotem = true;
        assertFalse(cfg.autoRefill());
        cfg.cheatsEnabled = true;
        assertTrue(cfg.autoRefill());
        cfg.enabled = false;
        assertFalse(cfg.autoRefill());
    }
}
