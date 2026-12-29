package com.oneswap.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AimProjectionTest {
    @Test
    void centeredAndVisiblePointsUseExactPixels() {
        assertEquals(new AimProjection(160, 90, false), AimProjection.place(0, 0, false, 321, 181));
        assertEquals(new AimProjection(134, 94, false), AimProjection.place(-26, 4, false, 320, 180));
    }

    @Test
    void rearDirectionsAndOffscreenPointsKeepBearingAndAvoidHotbar() {
        assertEquals(new AimProjection(16, 90, true), AimProjection.place(-1, 0, true, 320, 180));
        assertEquals(new AimProjection(160, 16, true), AimProjection.place(0, -1, true, 320, 180));
        assertEquals(new AimProjection(205, 135, true), AimProjection.place(250, 250, false, 320, 180));
        assertEquals(new AimProjection(304, 90, true), AimProjection.place(0, 0, true, 320, 180));
        assertNull(AimProjection.place(0, Double.NaN, true, 300, 200));
        assertNull(AimProjection.place(0, 0, false, 20, 20));
    }
}
