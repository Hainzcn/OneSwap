package com.oneswap.core;

import org.junit.jupiter.api.Test;

import static com.oneswap.core.MaceWindow.Cue.*;
import static org.junit.jupiter.api.Assertions.*;

class MaceWindowTest {
    private final MaceWindow.Timeline timeline = new MaceWindow.Timeline();

    @Test
    void onlyRecentUnattemptedOpportunitiesProduceAMiss() {
        assertNull(timeline.update(true, false, null));
        assertEquals(WAIT, timeline.update(false, true, WAIT));
        assertEquals(READY, timeline.update(false, true, READY));
        assertNull(timeline.update(false, true, null));
        for (int t = 0; t < 6; t++) {
            assertEquals(MISSED, timeline.update(true, false, null));
        }
        assertNull(timeline.update(true, false, null));
    }

    @Test
    void waitingWithoutReachOrAnOldOpportunityDoesNotCountAsMissed() {
        for (var cue : new MaceWindow.Cue[] {WAIT, DETACH, SHIELD}) {
            assertEquals(cue, timeline.update(false, true, cue));
            assertNull(timeline.update(true, false, null));
        }
        timeline.update(false, true, READY);
        for (int i = 0; i < 4; i++) {
            timeline.update(false, true, WAIT);
        }
        assertNull(timeline.update(true, false, null));
    }

    @Test
    void attackAndResetSuppressAStaleMiss() {
        timeline.update(false, true, READY);
        timeline.strike();
        assertNull(timeline.update(false, true, READY));
        assertNull(timeline.update(true, false, null));
        assertEquals(DETACH, timeline.update(false, true, DETACH));
        assertNull(timeline.update(true, false, null));
        assertEquals(SHIELD, timeline.update(false, true, SHIELD));
        timeline.clear();
        assertNull(timeline.update(true, false, null));
    }
}
