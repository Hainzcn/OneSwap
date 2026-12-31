package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AttackSignals.Sound;
import com.oneswap.core.AttackSignals.Swing;
import com.oneswap.core.ThreatAwareness.Charge;
import com.oneswap.core.ThreatAwareness.State;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Identifier;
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

    private static final ThreatSource PLAYER = new ThreatSource(A, 1, Identifier.ofVanilla("player"), "", null);
    private static final ThreatSource MOB = new ThreatSource(B, 11, Identifier.ofVanilla("skeleton"), "", null);
    private static final ThreatSource BLAZE = new ThreatSource(A, 1, Identifier.ofVanilla("blaze"), "", null);
    private static final ThreatSource GUARDIAN = new ThreatSource(A, 5, Identifier.ofVanilla("guardian"), "", null);

    private CombatScene.Mark marker(State state, boolean locked) {
        return CombatScene.compose(1, A, TargetScan.Kind.FRIEND, state, true, true,
                new CombatScene.Details(false, false, false, false, null, null, locked, null, null));
    }

    @BeforeAll
    static void registries() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    @Test
    void aPlayerAttackOnlyTriggersTheRedDirectionAndDoesNotImplyBowAim() {
        var book = new ThreatAwareness();
        book.signal(PLAYER, FRONT, null, 2);
        var attack = book.snapshot(2).getFirst();
        assertEquals(0, attack.aimStrength(2));
        assertEquals(1, attack.attackStrength(2));
        assertEquals(State.NONE, book.state(A, 1, 2));
        assertFalse(attack.expired(15));
        assertTrue(attack.expired(16));
        assertTrue(book.snapshot(16).isEmpty());
    }

    @Test
    void bowWarningUsesYellowAndNeverContributesToRedNameDamage() {
        var book = new ThreatAwareness();
        var ledger = new DamageLedger();
        var source = new DamageLedger.Source(A, true);
        ledger.sample(1, 20, 3, true);
        book.signal(PLAYER, FRONT, Charge.UNKNOWN, 1);
        var aim = book.snapshot(1).getFirst();
        assertEquals(1, aim.aimStrength(1.99));
        assertEquals(0, aim.attackStrength(1));
        assertEquals(new State(false, 200, null), book.state(A, 1, 1));
        book.signal(PLAYER, FRONT, null, 2);
        assertEquals(1, book.snapshot(2).getFirst().attackStrength(2));
        assertEquals(new State(false, 199, null), book.state(A, 1, 2));
        ledger.accept(source);
        ledger.sample(2, 20, 3, true);
        assertFalse(ledger.hostile(A));
        ledger.accept(source);
        ledger.sample(3, 18, 0, true);
        assertFalse(ledger.hostile(A));
        assertEquals(0xFFD65A, marker(book.state(A, 1, 3), false).style().rgb());
        assertEquals(0xFFD65A, marker(book.state(A, 1, 3), true).style().rgb());
        ledger.accept(source);
        ledger.sample(4, 17.99f, 0, true);
        assertTrue(ledger.hostile(A));
        assertEquals(0xFF425A, marker(State.RED, true).style().rgb());
    }

    @Test
    void bowWarningLastsTwoHundredTicksRefreshesOnlyOnAimAndFadesDuringTheLastTen() {
        var book = new ThreatAwareness();
        book.signal(PLAYER, FRONT, Charge.UNKNOWN, 5);
        var cue = book.snapshot(5).getFirst();
        assertTrue(book.snapshot(14).isEmpty());
        assertEquals(new State(false, 191, null), book.state(A, 1, 14));
        assertEquals(State.NONE, book.state(A, 2, 14));
        assertFalse(cue.expired(204));
        assertTrue(cue.expired(205));
        assertEquals(new State(false, 1, null), book.state(A, 1, 204));
        assertEquals(State.NONE, book.state(A, 1, 205));
        assertEquals(1, new State(false, 10, null).strength(0));
        assertEquals(0.5f, new State(false, 5, null).strength(0));
        assertEquals(0, new State(false, 1, null).strength(1));
        for (int left = 10; left > 0; left--) {
            var warning = new State(false, left, null);
            assertTrue(warning.strength(0) > warning.strength(0.5f));
            assertTrue(warning.strength(0.5f) > warning.strength(1));
            assertEquals(warning.strength(1), new State(false, left - 1, null).strength(0));
        }
        book.signal(PLAYER, FRONT, Charge.UNKNOWN, 300);
        book.signal(PLAYER, FRONT, Charge.UNKNOWN, 495);
        assertEquals(new State(false, 200, null), book.state(A, 1, 495));
        book.signal(PLAYER, FRONT, null, 694);
        assertEquals(new State(false, 1, null), book.state(A, 1, 694));
        assertEquals(State.NONE, book.state(A, 1, 695));
        assertFalse(book.snapshot(695).getFirst().expired(695));
    }

    @Test
    void aimedMobTurnsRedWithoutRecordingDamageAndCannotBeDowngradedByNewAim() {
        var book = new ThreatAwareness();
        book.signal(MOB, FRONT, Charge.UNKNOWN, 1);
        assertEquals(new State(false, 0, Charge.UNKNOWN), book.state(B, 11, 1));
        assertEquals(0xFFD65A, marker(book.state(B, 11, 1), true).style().rgb());
        book.signal(MOB, FRONT, null, 2);
        book.signal(MOB, FRONT, Charge.UNKNOWN, 3);
        assertEquals(new State(true, 0, Charge.UNKNOWN), book.state(B, 11, 3));
        assertEquals(0xFF425A, marker(book.state(B, 11, 3), false).style().rgb());
        assertFalse(DamageLedger.INSTANCE.attackedBy(B));
        assertFalse(DamageLedger.INSTANCE.hostile(B));
        assertEquals(State.NONE, book.state(B, 12, 3));
        assertTrue(book.snapshot(16).isEmpty());
        assertEquals(State.RED, book.state(B, 11, 101));
        assertEquals(State.NONE, book.state(B, 11, 102));
        book.signal(new ThreatSource(B, 12, MOB.type(), "", null), FRONT, Charge.UNKNOWN, 20);
        assertEquals(new State(false, 0, Charge.UNKNOWN), book.state(B, 12, 20));
        assertEquals(0, book.snapshot(20).getFirst().attackStrength(20));
    }

    @Test
    void onlyConfirmedBowTicksRefreshMemoryAcrossRedChangesAndBriefReentry() {
        var book = new ThreatAwareness();
        var history = new ShotHistory();
        var key = new ShotHistory.Key(A, 1, ProjectileForecast.Kind.ARROW, true);
        for (int t = 0; t <= 212; t++) {
            var held = new RangedShot.Held(RangedShot.Weapon.BOW, net.minecraft.util.Hand.MAIN_HAND, t);
            boolean inRange = t <= 12 || t >= 200 && t < 210;
            if (history.focused(key, held, t, inRange ? 0 : 30, 0, 16)) {
                book.signal(PLAYER, FRONT, Charge.UNKNOWN, t);
            }
            var state = book.state(A, 1, t);
            boolean red = t == 11 || t == 211;
            var mark = marker(state.withRed(red), false);
            assertEquals(t >= 10 && t <= 12, mark.style().glyph() == CombatScene.Glyph.ALERT);
            assertEquals(red ? 0xFF425A : t >= 10 && t < 212 ? 0xFFD65A : 0xFFFFFF, mark.style().rgb());
            assertEquals(t < 10 ? 0 : Math.min(200, 212 - t), state.bowTicks());
            assertEquals(state.aiming() ? 7 : 5, mark.style().size());
        }
    }

    @Test
    void beamStopsImmediatelyEvenWhileItsArcFadesAndNewRoundsNeverBlend() {
        var book = new ThreatAwareness();
        book.signal(MOB, FRONT, Charge.at(0, 0.25f), 10);
        book.signal(MOB, FRONT, Charge.at(0, 0.5f), 11);
        assertEquals(0.375f, book.state(B, 11, 11).preparation().amount(0.5f));
        assertEquals(State.NONE, book.state(B, 11, 12));
        assertFalse(book.snapshot(12).isEmpty());
        book.signal(MOB, FRONT, Charge.at(0, 0.1f), 13);
        assertEquals(0.1f, book.state(B, 11, 13).preparation().amount(0));
        book.signal(MOB, FRONT, Charge.at(1, 0.3f), 14);
        assertEquals(0.3f, book.state(B, 11, 14).preparation().amount(0));
        assertEquals(State.NONE, book.state(B, 12, 14));
    }

    @Test
    void eachFrameUsesTheLatestConsecutivePositionAndSmoothlyFadesAfterExpiry() {
        var book = new ThreatAwareness();
        book.signal(PLAYER, FRONT, Charge.UNKNOWN, 10);
        var first = book.snapshot(10);
        book.signal(PLAYER, FRONT.add(1, 0, 0), Charge.UNKNOWN, 11);
        book.signal(PLAYER, FRONT.add(1, 0, 0), null, 11);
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
        book.signal(PLAYER, FRONT.negate().multiply(10), Charge.UNKNOWN, 12);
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
    @Test
    void refreshingAnOldProjectileDoesNotMoveTheNextAimOrRestartAMeleeArc() {
        var book = new ThreatAwareness();
        book.markAttack(BLAZE, FRONT, 2);
        assertEquals(State.RED, book.state(A, 1, 2));
        assertTrue(book.snapshot(2).isEmpty());
        book.signal(BLAZE, FRONT, Charge.UNKNOWN, 3);
        book.markAttack(BLAZE, FRONT.negate(), 4);
        assertEquals(FRONT, book.snapshot(4).getFirst().position(4, 1));
        book.signal(BLAZE, FRONT, null, 5);
        for (int t = 6; t < 40; t++) book.markAttack(BLAZE, FRONT.negate(), t);
        assertTrue(book.snapshot(40).isEmpty());
        assertEquals(State.RED, book.state(A, 1, 138));
        assertEquals(State.NONE, book.state(A, 1, 139));
    }
    @Test
    void frameAndArcShareOneChargeWithoutBlendingAcrossEvidenceOrRounds() {
        var book = new ThreatAwareness();
        var samples = List.of(Charge.at(1, 0.25f), Charge.at(1, 0.75f), Charge.interval(1, 0.9f),
                Charge.interval(2, 0.95f), Charge.interval(2, 1), Charge.interval(2, 1), Charge.UNKNOWN);
        for (int tick = 0; tick < samples.size(); tick++) {
            book.signal(BLAZE, FRONT, samples.get(tick), tick);
            var cue = book.snapshot(tick).getFirst();
            var state = book.state(A, 1, tick);
            var frame = marker(state, false);
            assertSame(state.preparation(), cue.preparation(tick));
            if (samples.get(tick).basis() == ThreatAwareness.Basis.UNKNOWN) {
                assertNull(frame.style().fill());
                assertEquals(CombatScene.Glyph.ALERT, frame.style().glyph());
            } else {
                assertSame(cue.preparation(tick), frame.style().fill());
                if (tick == 1) assertEquals(0.5f, frame.style().fill().amount(0.5f));
                if (tick == 2 || tick == 3) assertEquals(samples.get(tick).to(), frame.style().fill().amount(0));
            }
            assertTrue(book.impacts(tick).isEmpty());
            assertTrue(book.flights(tick).isEmpty());
            assertFalse(state.red());
        }
    }

    @Test
    void onlyConfirmedDischargeConsumesTheAimAndRepeatedDamageCannotRestartIt() {
        var book = new ThreatAwareness();
        book.signal(GUARDIAN, FRONT, Charge.at(0, 1), 18);
        assertTrue(book.recentAim(A, 5, 20));
        assertFalse(book.recentAim(A, 6, 20));
        assertFalse(book.recentAim(A, 5, 21));
        assertTrue(book.impacts(18).isEmpty());
        assertNull(book.snapshot(19).getFirst().preparation(19));
        book.signal(GUARDIAN, FRONT, Charge.at(0, 1), 20);
        book.discharge(GUARDIAN, FRONT, 20);
        book.discharge(GUARDIAN, FRONT.negate(), 21);
        book.signal(GUARDIAN, FRONT, Charge.at(0, 1), 21);
        assertFalse(book.state(A, 5, 20).aiming());
        assertTrue(book.snapshot(21).isEmpty());
        assertTrue(book.flights(21).isEmpty());
        var impact = book.impacts(21).getFirst();
        assertSame(GUARDIAN, impact.source());
        assertEquals(20, impact.tick());
        assertEquals(FRONT, impact.origin());
        assertEquals(1, impact.strength(26));
        assertEquals(0.5, impact.strength(30));
        assertTrue(book.impacts(34).isEmpty());
    }
    @Test
    void guardianThornsAreNotAConfirmedBeam() {
        assertTrue(AttackSignals.beamDamage(DamageTypes.INDIRECT_MAGIC));
        assertTrue(AttackSignals.beamDamage(DamageTypes.MOB_ATTACK));
        assertFalse(AttackSignals.beamDamage(DamageTypes.THORNS));
        assertFalse(AttackSignals.beamDamage(DamageTypes.MAGIC));
    }
}
