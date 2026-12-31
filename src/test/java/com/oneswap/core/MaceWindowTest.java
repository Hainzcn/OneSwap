package com.oneswap.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MaceWindowTest {
    private final MaceWindow.Approach standard = new MaceWindow.Approach(4, WeaponKind.MACE, false, 0);
    private final MaceWindow.Timeline timeline = new MaceWindow.Timeline();

    @Test
    void everyDescentStartsAtZeroEvenWithoutAnEarlierTarget() {
        assertFalse(timeline.update(false));
        for (int t = 0; t < 12; t++) {
            assertTrue(timeline.update(true));
            assertEquals(t, timeline.elapsed());
        }
        assertFalse(timeline.update(false));
        assertTrue(timeline.update(true));
        assertEquals(0, timeline.elapsed());
    }

    @Test
    void strikeStopsTrackingUntilDescentEndsOrSessionResets() {
        assertTrue(timeline.update(true));
        timeline.strike();
        assertFalse(timeline.update(true));
        assertFalse(timeline.update(true));
        assertFalse(timeline.update(false));
        assertTrue(timeline.update(true));
        timeline.strike();
        timeline.clear();
        assertTrue(timeline.update(true));
        assertEquals(0, timeline.elapsed());
    }

    @Test
    void leadTimeSupportsSubTickTimingWithoutChangingReadiness() {
        var next = new MaceReach.Window(4.6, 7);
        var cue = standard.timing(next, false, false, null);
        assertEquals(0.6, cue.countdown(0), 1e-6);
        assertEquals(0.1, cue.countdown(0.5f), 1e-6);
        assertEquals(0, cue.countdown(0.7f));
        assertFalse(cue.inRange());
        assertFalse(cue.signal(0.5f));
        assertTrue(cue.signal(0.7f));
        var immediate = new MaceWindow.Approach(0, WeaponKind.AXE, false, 0);
        var zero = immediate.timing(new MaceReach.Window(0.2, 1), true, false, null);
        assertFalse(zero.signal(0.9f));
        assertTrue(immediate.timing(new MaceReach.Window(0, 1), true, false, zero).signal(0));
        assertEquals(4.6, new MaceWindow.Approach(0, WeaponKind.MACE, false, 0).timing(next, false, true, null).countdown(0));
        assertEquals(0, new MaceWindow.Approach(4.6, WeaponKind.MACE, false, 0).timing(next, false, false, null).countdown(0));
    }

    @Test
    void shortWindowsDoNotFlashOrRemainGreenAfterLeaving() {
        var late = new MaceReach.Window(2, 3);
        var first = standard.timing(late, false, false, null);
        assertFalse(Double.isFinite(first.countdown(0)));
        var early = standard.timing(new MaceReach.Window(4, 5), false, false, null);
        assertEquals(0, early.countdown(0));
        var active = standard.timing(late, false, false, early);
        assertEquals(0, active.countdown(0));
        var now = standard.timing(new MaceReach.Window(0, 0), false, false, null);
        assertTrue(now.inRange());
        assertFalse(Double.isFinite(standard.timing(null, false, true, now).countdown(0)));
    }

    @Test
    void onlyMainHandAxeSuppressesShieldWarningWithoutChangingTime() {
        for (var hand : WeaponKind.values()) {
            var approach = new MaceWindow.Approach(4, hand, false, 0);
            for (double time : new double[] {0, 4, 8}) {
                var window = new MaceReach.Window(time, 10);
                var ordinary = approach.timing(window, false, false, null);
                var blocking = approach.timing(window, true, false, null);
                assertFalse(ordinary.shield());
                assertEquals(hand != WeaponKind.AXE, blocking.shield());
                assertEquals(ordinary.countdown(0), blocking.countdown(0));
                assertEquals(time == 0, blocking.inRange());
            }
        }
    }

    @Test
    void uniformDescentStartsAtApexAcrossLongGlideAndDetachment() {
        MaceWindow.Timing previous = null;
        for (int tick = 0; tick <= 50; tick++) {
            boolean gliding = tick < 43;
            var approach = new MaceWindow.Approach(4, WeaponKind.AXE, gliding, tick);
            var timing = approach.timing(new MaceReach.Window(54 - tick, 56 - tick), false, false, previous);
            assertEquals(gliding, timing.gliding());
            assertEquals(1 - tick / 50.0, timing.opening(0), 1e-8);
            assertEquals(Math.max(0, 1 - (tick + 0.5) / 50), timing.opening(0.5f), 1e-8);
            assertEquals(tick == 50, timing.signal(0));
            previous = timing;
        }
    }

    @Test
    void changesInSpeedKeepThePreviousOpeningAndLateAcquisitionUsesElapsedTime() {
        var glide = new MaceWindow.Approach(4, WeaponKind.MACE, true, 20);
        var first = glide.timing(new MaceReach.Window(24, 25), false, true, null);
        assertEquals(0.5, first.opening(0));
        var faster = glide.timing(new MaceReach.Window(12, 13), false, true, first);
        assertEquals(first.opening(1), faster.opening(0), 1e-8);
        var detached = new MaceWindow.Approach(4, WeaponKind.MACE, false, 22);
        var slower = detached.timing(new MaceReach.Window(16, 17), false, true, faster);
        assertEquals(faster.opening(1), slower.opening(0), 1e-8);
        assertTrue(slower.opening(1) < faster.opening(1));
        assertFalse(detached.timing(null, false, true, slower).signal(0));
    }

    @Test
    void closedCornersSurviveDetachment() {
        var glide = new MaceWindow.Approach(4, WeaponKind.MACE, true, 30);
        var cue = glide.timing(new MaceReach.Window(4, 5), false, true, null);
        assertTrue(cue.signal(0) && cue.gliding());
        assertEquals(0, cue.opening(0));
        var released = new MaceWindow.Approach(4, WeaponKind.MACE, false, 31)
                .timing(new MaceReach.Window(3, 3.8), false, true, cue);
        assertTrue(released.signal(0));
        assertFalse(released.gliding());
        assertEquals(0, released.opening(0));
    }
}
