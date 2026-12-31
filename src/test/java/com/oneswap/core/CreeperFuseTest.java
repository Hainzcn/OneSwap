package com.oneswap.core;

import com.oneswap.core.ThreatAwareness.Basis;
import com.oneswap.core.ThreatAwareness.Charge;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CreeperFuseTest {
    private static final UUID ID = new UUID(0, 1);

    private static CreeperFuse fuse(double distance, boolean charged, int elapsed) {
        return CreeperFuse.sample(ID, 5, new Vec3d(0, 0, distance), Vec3d.ZERO, 3, charged, elapsed, 30);
    }

    @Test
    void onlyPrimingOrIgnitedCreepersInRangeProvideProgress() {
        assertFalse(CreeperFuse.priming(-1, false));
        assertFalse(CreeperFuse.priming(0, false));
        assertTrue(CreeperFuse.priming(1, false));
        assertTrue(CreeperFuse.priming(-1, true));
        assertEquals(3, fuse(6, false, 4).power());
        assertNull(fuse(6.01, false, 4));
        assertEquals(6, fuse(12, true, 4).power());
        assertNull(fuse(12.01, true, 4));
        assertNull(CreeperFuse.sample(ID, 5, new Vec3d(0, 5, 5), Vec3d.ZERO, 3, false, 17, 30));
    }

    @Test
    void realFuseReachesFullTwoTicksAfterTheVanillaFlashAndNeverClaimsAnExplosion() {
        var book = new ThreatAwareness();
        var source = new ThreatSource(ID, 5, Identifier.ofVanilla("creeper"), "", null);
        for (int t = 0; t <= 35; t++) {
            var f = fuse(4, false, t);
            assertEquals(Basis.OBSERVED, f.charge().basis());
            assertEquals(Math.min(1, t / 30f), f.charge().to());
            book.signal(source, f.feet(), f.charge(), t);
            assertFalse(book.state(ID, 5, t).red());
            assertTrue(book.impacts(t).isEmpty());
            assertEquals(0, book.snapshot(t).getFirst().attackStrength(t));
        }
        assertNull(book.snapshot(36).getFirst().preparation(36));
        assertFalse(book.state(ID, 5, 36).aiming());
        book.signal(source, Vec3d.ZERO, fuse(4, true, 19).charge(), 38);
        assertEquals(19 / 30f, book.state(ID, 5, 38).preparation().amount(0));
        assertEquals(Charge.UNKNOWN, CreeperFuse.sample(ID, 5, Vec3d.ZERO, Vec3d.ZERO, 3, false, 5, 0).charge());
    }

    @Test
    void explosionRequiresMatchingPowerRangeAndOneUnambiguousCenter() {
        var plain = fuse(3, false, 28);
        var charged = fuse(3, true, 28);
        var active = List.of(plain, charged);
        assertSame(plain, CreeperFuse.match(active, plain.feet(), 3, Vec3d.ZERO));
        assertSame(charged, CreeperFuse.match(active, plain.feet(), 6, Vec3d.ZERO));
        assertNull(CreeperFuse.match(active, plain.feet(), 4, Vec3d.ZERO));
        assertNull(CreeperFuse.match(active, Vec3d.ZERO, 3, Vec3d.ZERO));
        assertNull(CreeperFuse.match(active, plain.feet(), 3, new Vec3d(0, 0, 10)));
        var other = CreeperFuse.sample(new UUID(0, 2), 9, plain.feet().add(0.25, 0, 0), Vec3d.ZERO,
                3, false, 8, 30);
        assertNull(CreeperFuse.match(List.of(plain, other), plain.feet(), 3, Vec3d.ZERO));
        assertNull(CreeperFuse.match(List.of(), plain.feet(), 3, Vec3d.ZERO));
    }
}
