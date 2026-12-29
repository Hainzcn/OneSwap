package com.oneswap.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ThreatTrackerTest {
    @Test
    void hostileThresholdIsStrictAndRenewalDoesNotKeepPreviousDamage() {
        var suspect = new ThreatTracker.Suspect();
        suspect.record(1, 5);
        assertFalse(suspect.hostile(1));
        suspect.record(2, 0.5F);
        assertTrue(suspect.hostile(2));
        suspect.record(1000, 1);
        assertTrue(suspect.hostile(2199));
        assertTrue(suspect.expired(2200));
        suspect.record(2200, 1);
        assertFalse(suspect.hostile(2200));
    }

    @Test
    void damageOutsideTheWindowDoesNotAccumulate() {
        var suspect = new ThreatTracker.Suspect();
        suspect.record(10, 3);
        suspect.record(1211, 3);
        assertFalse(suspect.hostile(1211));
        assertTrue(suspect.expired(2412));
    }
}
