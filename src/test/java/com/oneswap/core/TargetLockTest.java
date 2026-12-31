package com.oneswap.core;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TargetLockTest {
    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);

    @Test
    void intersectionsIncludeBothDepthsAndOffsetFrames() {
        var end = new Vec3d(0, 0, 96);
        var front = new Box(-1, -1, 3, 1, 1, 4);
        var rear = front.offset(0, 0, 40);
        var side = front.offset(5, 0, 0);
        var first = Targeting.contact(Vec3d.ZERO, end, front, true);
        assertTrue(first.body());
        assertEquals(3, first.point().z, 1e-8);
        assertEquals(43, Targeting.contact(Vec3d.ZERO, end, rear, false).point().z, 1e-8);
        var frame = Targeting.contact(Vec3d.ZERO, end, side, true);
        assertFalse(frame.body());
        assertEquals(side.getCenter(), frame.point());
        assertNull(Targeting.contact(Vec3d.ZERO, end, side, false));
        assertEquals(new Targeting.Contact(front.getCenter(), true),
                Targeting.contact(front.getCenter(), end, front, false));
    }

    private final TargetLock locks = new TargetLock();

    private boolean click(Set<UUID> ids, long time) {
        locks.begin(ids, time, true);
        return locks.finish();
    }

    @Test
    void singleClickTogglesOnlyItsHitsAndMixingMarkedAndUnmarkedSelectsBoth() {
        click(Set.of(FIRST, SECOND), 0);
        var snapshot = locks.selected();
        click(Set.of(FIRST), 100);
        assertEquals(Set.of(SECOND), locks.selected());
        assertEquals(Set.of(FIRST, SECOND), snapshot);
        click(Set.of(FIRST, SECOND), 200);
        assertEquals(snapshot, locks.selected());
        click(snapshot, 300);
        assertTrue(locks.selected().isEmpty());
    }

    @Test
    void sweepingFromAnExistingMarkAddsTargetsAndNeverErasesOnReentry() {
        click(Set.of(FIRST), 0);
        locks.begin(Set.of(FIRST), 1, true);
        locks.sample(Set.of(FIRST));
        locks.sample(Set.of());
        locks.sample(Set.of(SECOND));
        locks.sample(Set.of(FIRST));
        assertEquals(Set.of(FIRST, SECOND), locks.selected());
        assertFalse(locks.finish());
        assertEquals(Set.of(FIRST, SECOND), locks.selected());
        locks.sample(Set.of(new UUID(0, 3)));
        assertEquals(Set.of(FIRST, SECOND), locks.selected());
    }

    @Test
    void sweepFromBlankDoesNotCountAsDoubleClickAndClearingRequiresTwoBlankClicks() {
        click(Set.of(FIRST), 0);
        click(Set.of(), 1);
        locks.begin(Set.of(), 2, true);
        locks.sample(Set.of(SECOND));
        locks.sample(Set.of());
        assertFalse(locks.finish());
        assertFalse(click(Set.of(), 200));
        assertEquals(Set.of(FIRST, SECOND), locks.selected());
        assertTrue(click(Set.of(), 350_000_200));
        assertTrue(locks.selected().isEmpty());
    }

    @Test
    void suspensionKeepsMarksButEndsTheGestureAndPendingDoubleClick() {
        click(Set.of(FIRST), 0);
        locks.begin(Set.of(FIRST), 1, true);
        locks.cancel();
        locks.sample(Set.of(SECOND));
        assertFalse(locks.finish());
        assertFalse(click(Set.of(), 2));
        locks.cancel();
        assertFalse(click(Set.of(), 3));
        assertEquals(Set.of(FIRST), locks.selected());
    }

    @Test
    void lateOrInterruptedBlanksDoNotClearMarks() {
        click(Set.of(FIRST), 0);
        click(Set.of(), 1);
        assertFalse(click(Set.of(), 350_000_002));
        click(Set.of(SECOND), 350_000_003);
        assertFalse(click(Set.of(), 350_000_004));
        assertEquals(Set.of(FIRST, SECOND), locks.selected());
    }
}
