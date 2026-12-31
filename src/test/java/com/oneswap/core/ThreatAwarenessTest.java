package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AttackSignals.Sound;
import com.oneswap.core.AttackSignals.Swing;
import com.oneswap.core.ThreatAwareness.BowWarning;
import com.oneswap.core.ThreatAwareness.Tint;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ThreatAwarenessTest {
    private static final UUID A = new UUID(1, 2);
    private static final UUID B = new UUID(2, 3);
    private static final Vec3d FRONT = new Vec3d(0, 1, -2);

    @BeforeAll
    static void registries() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    @Test
    void aPlayerAttackOnlyTriggersTheRedDirectionAndDoesNotImplyBowAim() {
        var book = new ThreatAwareness();
        book.signal(A, 1, FRONT, true, true, 2);
        var attack = book.snapshot(2).getFirst();
        assertEquals(0, attack.aimStrength(2));
        assertEquals(1, attack.attackStrength(2));
        assertEquals(Tint.NONE, book.tag(A, 1, 2));
        assertFalse(attack.expired(15));
        assertTrue(attack.expired(16));
        assertTrue(book.snapshot(16).isEmpty());
    }

    @Test
    void bowWarningKeepsPlayerIdentityAndNeverContributesToRedNameDamage() {
        var book = new ThreatAwareness();
        var ledger = new DamageLedger();
        var source = new DamageLedger.Source(A, true);
        ledger.sample(1, 20, 3, true);
        book.signal(A, 1, FRONT, true, false, 1);
        var aim = book.snapshot(1).getFirst();
        assertEquals(1, aim.aimStrength(1.99));
        assertEquals(0, aim.attackStrength(1));
        assertEquals(new BowWarning(200), book.tag(A, 1, 1));
        book.signal(A, 1, FRONT, true, true, 2);
        assertEquals(1, book.snapshot(2).getFirst().attackStrength(2));
        assertEquals(new BowWarning(199), book.tag(A, 1, 2));
        ledger.accept(source);
        ledger.sample(2, 20, 3, true);
        assertFalse(ledger.hostile(A));
        ledger.accept(source);
        ledger.sample(3, 18, 0, true);
        assertFalse(ledger.hostile(A));
        assertEquals(0xFFFFFF, CombatScene.identity(TargetScan.Kind.FRIEND, book.tag(A, 1, 3), false));
        assertEquals(0xFFD65A, CombatScene.identity(TargetScan.Kind.FRIEND, book.tag(A, 1, 3), true));
        ledger.accept(source);
        ledger.sample(4, 17.99f, 0, true);
        assertTrue(ledger.hostile(A));
        assertEquals(0xFF425A, CombatScene.identity(TargetScan.Kind.FRIEND, Tint.RED, true));
    }

    @Test
    void bowWarningLastsTwoHundredTicksRefreshesOnlyOnAimAndFadesDuringTheLastTen() {
        var book = new ThreatAwareness();
        book.signal(A, 1, FRONT, true, false, 5);
        var cue = book.snapshot(5).getFirst();
        assertTrue(book.snapshot(14).isEmpty());
        assertEquals(new BowWarning(191), book.tag(A, 1, 14));
        assertEquals(Tint.NONE, book.tag(A, 2, 14));
        assertFalse(cue.expired(204));
        assertTrue(cue.expired(205));
        assertEquals(new BowWarning(1), book.tag(A, 1, 204));
        assertEquals(Tint.NONE, book.tag(A, 1, 205));
        assertEquals(1, new BowWarning(10).strength(0));
        assertEquals(0.5f, new BowWarning(5).strength(0));
        assertEquals(0, new BowWarning(1).strength(1));
        for (int left = 10; left > 0; left--) {
            var warning = new BowWarning(left);
            assertTrue(warning.strength(0) > warning.strength(0.5f));
            assertTrue(warning.strength(0.5f) > warning.strength(1));
            assertEquals(warning.strength(1), new BowWarning(left - 1).strength(0));
        }
        book.signal(A, 1, FRONT, true, false, 300);
        book.signal(A, 1, FRONT, true, false, 495);
        assertEquals(new BowWarning(200), book.tag(A, 1, 495));
        book.signal(A, 1, FRONT, true, true, 694);
        assertEquals(new BowWarning(1), book.tag(A, 1, 694));
        assertEquals(Tint.NONE, book.tag(A, 1, 695));
        assertFalse(book.snapshot(695).getFirst().expired(695));
    }

    @Test
    void aimedMobTurnsRedWithoutRecordingDamageAndCannotBeDowngradedByNewAim() {
        var book = new ThreatAwareness();
        book.signal(B, 11, FRONT, false, false, 1);
        assertEquals(Tint.YELLOW, book.tag(B, 11, 1));
        assertEquals(0xFFD65A, CombatScene.identity(TargetScan.Kind.MONSTER, book.tag(B, 11, 1), true));
        book.signal(B, 11, FRONT, false, true, 2);
        book.signal(B, 11, FRONT, false, false, 3);
        assertEquals(Tint.RED, book.tag(B, 11, 3));
        assertEquals(0xFF425A, CombatScene.identity(TargetScan.Kind.MONSTER, book.tag(B, 11, 3), false));
        assertFalse(DamageLedger.INSTANCE.attackedBy(B));
        assertFalse(DamageLedger.INSTANCE.hostile(B));
        assertEquals(Tint.NONE, book.tag(B, 12, 3));
        assertTrue(book.snapshot(16).isEmpty());
        assertEquals(Tint.RED, book.tag(B, 11, 101));
        assertEquals(Tint.NONE, book.tag(B, 11, 102));
        book.signal(B, 12, FRONT, false, false, 20);
        assertEquals(Tint.YELLOW, book.tag(B, 12, 20));
        assertEquals(0, book.snapshot(20).getFirst().attackStrength(20));
    }

    @Test
    void eachFrameUsesTheLatestConsecutivePositionAndSmoothlyFadesAfterExpiry() {
        var book = new ThreatAwareness();
        book.signal(A, 1, FRONT, true, false, 10);
        var first = book.snapshot(10);
        book.signal(A, 1, FRONT.add(1, 0, 0), true, false, 11);
        book.signal(A, 1, FRONT.add(1, 0, 0), true, true, 11);
        var cue = book.snapshot(11).getFirst();
        assertEquals(FRONT, first.getFirst().origin());
        assertEquals(FRONT.add(0.25, 0, 0), cue.position(11, 0.25f));
        assertEquals(cue.origin(), cue.position(12, 0));
        assertEquals(1, cue.aimStrength(12));
        assertEquals(0.5, cue.aimStrength(16), 1e-6);
        assertEquals(0, cue.aimStrength(20));
        assertEquals(1, cue.attackStrength(17));
        assertEquals(0.5, cue.attackStrength(21), 1e-6);
        assertEquals(0, cue.attackStrength(25));
        for (double t = 11; t <= 25; t += 0.125) {
            assertTrue(cue.aimStrength(t) >= cue.aimStrength(t + 0.125));
            assertTrue(cue.attackStrength(t) >= cue.attackStrength(t + 0.125));
        }
        book.signal(A, 1, FRONT.negate().multiply(10), true, false, 12);
        var warped = book.snapshot(12).getFirst();
        assertEquals(0, warped.origin().squaredDistanceTo(warped.position(12, 0)));
    }

    @Test
    void attackSoundOrShieldBlockRequiresOneRecentDirectedSwing() {
        var first = new Swing(A, 1, FRONT, 7, true);
        var second = new Swing(B, 2, FRONT.negate(), 8, true);
        var hit = new Sound(FRONT.add(0.1, 0, 0), 8, false);
        var block = new Sound(Vec3d.ZERO, 6, true);
        var swings = new HashMap<UUID, Swing>();
        var sounds = new ArrayList<Sound>();
        sounds.add(block);
        assertTrue(AttackSignals.paired(6, swings, sounds).isEmpty());
        swings.put(A, first);
        assertEquals(List.of(first), AttackSignals.paired(7, swings, sounds));
        assertTrue(sounds.isEmpty());
        assertTrue(swings.isEmpty());
        swings.put(A, first);
        swings.put(B, second);
        sounds.add(block);
        assertTrue(AttackSignals.paired(8, swings, sounds).isEmpty());
        assertTrue(sounds.isEmpty());
        assertTrue(AttackSignals.paired(10, swings, sounds).isEmpty());
        assertFalse(swings.containsKey(A));
        swings.clear();
        swings.put(A, first);
        sounds.add(hit);
        sounds.add(hit);
        assertEquals(List.of(first), AttackSignals.paired(8, swings, sounds));
        assertTrue(sounds.isEmpty());
        assertFalse(hit.matches(second));
        assertFalse(new Sound(FRONT, 10, false).matches(first));
        assertFalse(new Sound(FRONT, 4, true).matches(first));
        var mob = new Swing(A, 1, FRONT, 7, false);
        assertFalse(hit.matches(mob));
        assertTrue(block.matches(mob));
        assertTrue(AttackSignals.attackSound(SoundEvent.of(SoundEvents.ENTITY_PLAYER_ATTACK_NODAMAGE.id())));
        assertTrue(AttackSignals.attackSound(SoundEvents.ENTITY_PLAYER_ATTACK_WEAK));
        assertFalse(AttackSignals.attackSound(SoundEvents.ENTITY_PLAYER_HURT));
        assertFalse(AttackSignals.attackSound(SoundEvents.ENTITY_ARROW_SHOOT));
    }

    @Test
    void awarenessDoesNotDependOnTrajectoriesAutomaticTrackingOrCheats() {
        var cfg = OneSwapConfig.defaults();
        assertTrue(cfg.threatAwareness);
        assertFalse(cfg.incomingAim || cfg.incomingPaths || cfg.dangerWarning || cfg.hostilePlayerTracking);
        var options = ProjectileForecast.options(cfg, true);
        assertTrue(options.sense());
        assertFalse(options.guard());
        assertFalse(options.paths());
        assertFalse(ProjectileForecast.options(cfg, false).sense());
        cfg.threatAwareness = false;
        cfg.incomingPaths = true;
        assertFalse(ProjectileForecast.options(cfg, true).sense());
        assertTrue(ProjectileForecast.options(cfg, true).paths());
    }
}
