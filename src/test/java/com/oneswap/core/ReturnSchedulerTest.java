package com.oneswap.core;

import org.junit.jupiter.api.Test;

import static com.oneswap.core.ReturnScheduler.State.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ReturnSchedulerTest {
    @Test
    void explicitSlotChangeWinsOverDeadlineOrForcedSettlement() {
        var selection = new ReturnScheduler.Selection(4, 2, 100);
        assertEquals(WAIT, selection.evaluate(4, 99, false));
        assertEquals(RESTORE, selection.evaluate(4, 100, false));
        assertEquals(RESTORE, selection.evaluate(4, 99, true));
        assertEquals(CANCEL, selection.evaluate(0, 150, false));
        assertEquals(CANCEL, selection.evaluate(0, 90, true));
        assertEquals(CANCEL, new ReturnScheduler.Selection(2, 2, 100).evaluate(2, 100, true));
    }

    @Test
    void deadlineCanCrossTheNanoTimeSignBoundary() {
        var selection = new ReturnScheduler.Selection(1, 0, Long.MIN_VALUE + 1);
        assertEquals(WAIT, selection.evaluate(1, Long.MAX_VALUE, false));
        assertEquals(RESTORE, selection.evaluate(1, Long.MIN_VALUE + 2, false));
    }
}
