package com.oneswap.gui;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.ThreatSource;
import com.oneswap.core.ThreatAwareness.Basis;
import com.oneswap.core.ThreatAwareness.Burst;
import com.oneswap.core.ThreatAwareness.Impact;
import com.oneswap.core.ThreatAwareness.Charge;
import com.oneswap.core.ThreatAwareness.Cue;
import com.oneswap.core.ThreatAwareness.Flight;
import com.oneswap.core.ThreatAwareness.Phase;
import net.minecraft.client.gui.ScreenRect;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.BufferAllocator;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix3x2f;
import org.junit.jupiter.api.Test;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.oneswap.gui.ThreatArcs.*;
import static org.junit.jupiter.api.Assertions.*;

class ThreatArcsTest {
    static final UUID SHOOTER = new UUID(10, 1);
    static final Vec3d FRONT = new Vec3d(0, 0, -1);
    static final Burst SHOT = new Burst(new UUID(2, 20), SHOOTER, 5, 20, FRONT);

    static ThreatSource source(String type) {
        return new ThreatSource(SHOOTER, 5, Identifier.ofVanilla(type), "", null);
    }

    static Cue aim(int tick, Vec3d direction) {
        return new Cue(source("player"), direction, direction, tick, -100, -100, -100, Charge.UNKNOWN);
    }

    static Flight shot(int id, Burst burst, Phase phase, double t, Vec3d direction) {
        return new Flight(new UUID(7, id), id, Kind.ARROW, burst, source("skeleton"), direction, phase, t, 20);
    }

    static Plan frame(ThreatMotion motion, long now, Flight... shots) {
        return frame(motion, now, List.of(), shots);
    }

    static Plan frame(ThreatMotion motion, long now, List<Cue> cues, Flight... shots) {
        return motion.sample(1, 20, 0, now, d -> Math.atan2(d.z, d.x), Vec3d.ZERO, cues, List.of(shots), List.of());
    }

    @Test
    void singleReplacementAtEveryFrameRateAndAfterAStall() {
        for (var fps : List.of(30, 60, 144, 5)) {
            var motion = new ThreatMotion();
            assertEquals(0xE6FFD65A, frame(motion, 0, List.of(aim(20, FRONT))).inner().getFirst().color());
            var arrow = shot(8, SHOT, Phase.DIRECT, 12, FRONT);
            double previous = 0;
            boolean shrinking = false;
            for (int i = 0; i <= fps; i++) {
                long t = Math.round(i * 1000.0 / fps);
                var plan = frame(motion, t, arrow);
                assertEquals(1, plan.inner().size());
                var arc = plan.inner().getFirst();
                assertEquals(RED, arc.color() & 0xffffff);
                assertEquals(-Math.PI / 2, arc.angle(), 1e-7);
                if (i == 0) assertEquals(0xFFFF425A, arc.color());
                if (arc.kick() < previous) shrinking = true;
                if (shrinking) assertTrue(arc.kick() <= previous);
                if (t >= 144) assertEquals(0, arc.kick());
                previous = arc.kick();
            }
        }
    }

    @Test
    void exactPeakAndColorTimingDoNotChangeTheRealRisk() {
        for (var phase : List.of(Phase.DIRECT, Phase.BLAST, Phase.MISS, Phase.UNKNOWN)) {
            var motion = new ThreatMotion();
            var arrow = shot(7, SHOT, phase, 3, FRONT);
            long[] times = {0, 24, 48, 84, 96, 144, 200};
            double[] kick = {0, 0.875, 1, 0.68359375, 0.5, 0, 0};
            for (int i = 0; i < times.length; i++) {
                var plan = frame(motion, times[i], arrow);
                var arc = plan.inner().getFirst();
                assertEquals(kick[i], arc.kick(), 1e-8);
                assertEquals(16 + kick[i] * 5.6, Math.toDegrees(arc.span()), 1e-8);
                int target = phase == Phase.BLAST ? AMBER : phase == Phase.MISS ? ORANGE : RED;
                if (times[i] <= 48) assertEquals(0xFFFF425A, arc.color());
                if (times[i] >= 84) assertEquals(target, arc.color() & 0xffffff);
                if (times[i] == 144) {
                    int alpha = phase.danger() ? 230 : phase == Phase.UNKNOWN ? 129 : 212;
                    assertEquals(alpha, arc.color() >>> 24);
                }
                assertEquals(phase.danger(), !plan.waves().isEmpty());
                if (phase.danger()) {
                    assertEquals(target, arc.wave().rgb());
                    assertEquals(1, arc.wave().progress());
                    assertEquals(0.95, arc.wave().outer());
                }
            }
        }
    }

    @Test
    void visibleReleasePeakSurvivesCoarseFrameSamplingWithoutExtendingTheWave() {
        for (int fps : List.of(30, 60, 144)) {
            var motion = new ThreatMotion();
            var shot = shot(1, SHOT, Phase.DIRECT, 8, FRONT);
            int strongFrames = 0;
            for (int i = 0; i < fps; i++) {
                long time = Math.round(i * 1000.0 / fps);
                var plan = frame(motion, time, shot);
                if (plan.inner().getFirst().kick() >= 0.85) strongFrames++;
                assertEquals(8.0 / 11, plan.waves().getFirst().wave().progress());
                double[] span = new double[2];
                mesh(plan, 480, (a, b, inner, outer, start, end) -> {
                    if (inner < innerRadius(480)) span[0] += b - a;
                    if (outer > outerRadius(480)) span[1] += b - a;
                });
                assertEquals(plan.inner().getFirst().span(), span[0], 1e-8);
                assertEquals(SPAN, span[1], 1e-8);
            }
            assertTrue(strongFrames >= fps / 20);
        }
    }

    @Test
    void remainingTicksHaveOneFractionalCorrectionAndNoIndependentTimer() {
        var motion = new ThreatMotion();
        for (double time : new double[]{32, 16, 14, 12, 10, 8, 6, 5, 3, 5.1, 10.5, 15.999, 16.5}) {
            for (float partial : new float[]{0, 0.25f, 0.99f}) {
                var arrow = shot(5, null, Phase.DIRECT, time, FRONT);
                var plan = motion.sample(1, 20, partial, 8020, d -> 0, Vec3d.ZERO, List.of(), List.of(arrow), List.of());
                var arc = plan.inner().getFirst();
                assertEquals(0, arc.kick());
                double p = Math.clamp((16 - (time - partial)) / 11, 0, 1);
                if (p == 0) assertTrue(plan.waves().isEmpty());
                else {
                    assertEquals(p, arc.wave().progress(), 1e-8);
                    double u = Math.max(0, 2 * p - 1);
                    assertEquals(0.95 * u * u * (3 - 2 * u), arc.wave().outer(), 1e-8);
                }
            }
        }
    }

    @Test
    void dodgeRemovesOuterImmediatelyAndReentryUsesCurrentEstimateWithoutReplay() {
        var motion = new ThreatMotion();
        var danger = shot(1, SHOT, Phase.DIRECT, 6, FRONT);
        var miss = shot(1, SHOT, Phase.MISS, 0, FRONT);
        var unknown = shot(1, SHOT, Phase.UNKNOWN, 0, FRONT);
        var old = frame(motion, 0, danger).waves().getFirst().wave();
        assertTrue(old.outer() > 0);
        var fade = frame(motion, 120, miss).waves().getFirst().wave();
        assertEquals(old.progress(), fade.progress());
        assertEquals(0, fade.outer());
        assertFalse(fade.edge());
        var halfway = frame(motion, 160, miss).inner().getFirst();
        assertEquals(0.5, halfway.wave().fill());
        assertEquals(ORANGE, halfway.color() & 0xffffff);
        var reentry = frame(motion, 170, shot(1, SHOT, Phase.BLAST, 3, FRONT)).waves().getFirst();
        assertEquals(0.95, reentry.wave().outer());
        assertEquals(AMBER, reentry.wave().rgb());
        assertEquals(0, reentry.kick());
        assertTrue(frame(motion, 190, unknown).waves().isEmpty());
        assertEquals(0x8CFF425A, frame(motion, 245, unknown).inner().getFirst().color());
        assertTrue(frame(motion, 450, unknown).inner().isEmpty());
        assertEquals(0, frame(motion, 850, danger).inner().getFirst().kick());
        frame(motion, 900, miss);
        assertTrue(frame(motion, 980, miss).waves().isEmpty());
        assertEquals(230, frame(motion, 1020, miss).inner().getFirst().color() >>> 24);
        assertEquals(115, frame(motion, 1090, miss).inner().getFirst().color() >>> 24);
        assertTrue(frame(motion, 1160, miss).inner().isEmpty());
    }

    @Test
    void onlyConfirmedContactFadesAnAlreadyVisibleOuterArc() {
        for (double t : List.of(12.0, 6.0, 3.0)) {
            var motion = new ThreatMotion();
            var danger = shot(1, SHOT, Phase.BLAST, t, FRONT);
            var end = shot(1, SHOT, Phase.RESOLVED, 0, FRONT);
            var outer = frame(motion, 0, danger).waves().getFirst().wave().outer();
            var contact = frame(motion, 10, end);
            assertTrue(contact.inner().isEmpty());
            assertEquals(outer > 0, !contact.waves().isEmpty());
            if (outer > 0) {
                var echo = frame(motion, 60, end).waves().getFirst().wave();
                assertEquals(0, echo.fill());
                assertEquals(outer * 0.5, echo.outer());
                assertFalse(echo.edge());
            }
            assertTrue(frame(motion, 110, end).waves().isEmpty());
            var removed = new ThreatMotion();
            frame(removed, 0, danger);
            assertEquals(Plan.EMPTY, frame(removed, 10));
        }
    }

    @Test
    void orderIsStableAcrossTheSeamAndNeverMixesWaveColors() {
        var motion = new ThreatMotion();
        var a = shot(1, null, Phase.BLAST, 5, new Vec3d(-1, 0, 0.03));
        var b = shot(2, null, Phase.DIRECT, 6, new Vec3d(-1, 0, -0.03));
        for (var volley : List.of(List.of(a, b), List.of(b, a))) {
            var plan = frame(motion, 0, volley.toArray(Flight[]::new));
            assertEquals(1, plan.inner().size());
            assertEquals(a.uuid(), plan.inner().getFirst().id());
            assertEquals(a.uuid(), plan.waves().getFirst().id());
            assertEquals(AMBER, plan.waves().getFirst().wave().rgb());
            assertFalse(plan.warning(true, a.uuid()));
            assertFalse(plan.warning(true, b.uuid()));
            assertTrue(plan.warning(false, a.uuid()));
            assertTrue(Plan.EMPTY.warning(true, a.uuid()));
        }
        var tie = shot(2, null, Phase.DIRECT, 5, b.direction());
        assertEquals(b.uuid(), frame(motion, 10, a, tie).inner().getFirst().id());
        var later = shot(1, null, Phase.DIRECT, 5, a.direction());
        assertEquals(b.uuid(), frame(motion, 20, later, tie).waves().getFirst().id());
        assertEquals(a.uuid(), frame(new ThreatMotion(), 0, tie, later).waves().getFirst().id());
        assertEquals(Math.PI, Math.abs(ThreatMotion.turn(Math.PI - 0.03, -Math.PI + 0.03, 0.5)), 1e-8);
    }

    @Test
    void volleyKicksOnceAndNewAimSharesTheOldBandOnlyIfExpanded() {
        var motion = new ThreatMotion();
        var a = shot(1, SHOT, Phase.DIRECT, 8, FRONT);
        var b = shot(2, SHOT, Phase.BLAST, 9, new Vec3d(1, 0, 0));
        frame(motion, 0, a, b);
        var peak = frame(motion, 48, b, a);
        assertEquals(1, peak.inner().stream().filter(arc -> arc.kick() > 0).count());
        var aim = List.of(aim(20, FRONT));
        var next = frame(motion, 144, aim, a);
        assertEquals(SHOOTER, next.inner().getFirst().id());
        assertEquals(a.uuid(), next.waves().getFirst().id());
        var far = frame(motion, 150, aim, shot(1, SHOT, Phase.DIRECT, 17, FRONT));
        assertEquals(a.uuid(), far.inner().getFirst().id());
        assertTrue(far.waves().isEmpty());
        var newShot = new Burst(new UUID(0, 3), SHOOTER, 5, 20, FRONT);
        var c = shot(3, newShot, Phase.DIRECT, 14, FRONT);
        frame(motion, 160, c, a);
        var repeat = frame(motion, 208, a, c);
        assertEquals(1, repeat.inner().getFirst().kick());
        assertEquals(c.uuid(), repeat.inner().getFirst().id());
        assertEquals(a.uuid(), repeat.waves().getFirst().id());
    }

    @Test
    void handoffUsesTheLastAimAndPauseFreezesTheAbsoluteClock() {
        var motion = new ThreatMotion();
        var right = new Vec3d(1, 0, 0);
        var arrow = shot(1, SHOT, Phase.DIRECT, 8, right);
        frame(motion, 0, List.of(aim(20, FRONT)));
        assertEquals(-Math.PI / 2, frame(motion, 10, arrow).inner().getFirst().angle());
        motion.pause(34);
        motion.pause(900);
        assertEquals(0.875, frame(motion, 1034, arrow).inner().getFirst().kick());
        assertEquals(-Math.PI / 4, frame(motion, 1106, arrow).inner().getFirst().angle(), 1e-7);
        assertEquals(0, frame(motion, 1154, arrow).inner().getFirst().angle(), 1e-7);
        assertEquals(0, frame(new ThreatMotion(), 10, shot(1, SHOT, Phase.DIRECT, 4, right)).inner().getFirst().angle());
        assertEquals(Plan.EMPTY, motion.sample(2, 0, 0, 2000, d -> 0, Vec3d.ZERO, List.of(), List.of(), List.of()));
        motion.reset();
        assertEquals(Plan.EMPTY, frame(motion, 2200));
    }

    @Test
    void staticArcUsesOneContinuousTranslucentStripWithoutOutline() {
        var arc = frame(new ThreatMotion(), 0, shot(1, null, Phase.DIRECT, 24, FRONT));
        var band = new Band(arc, new Matrix3x2f().translate(150, 100), 200, new ScreenRect(84, 34, 132, 132));
        var format = VertexFormats.POSITION_COLOR;
        try (var allocator = new BufferAllocator(1024)) {
            var buffer = new BufferBuilder(allocator, VertexFormat.DrawMode.QUADS, format);
            band.setupVertices(buffer);
            try (var mesh = buffer.end()) {
                assertEquals(48, mesh.getDrawParameters().vertexCount());
                var data = mesh.getBuffer().order(ByteOrder.nativeOrder());
                for (int i = 0; i < 48; i++) {
                    int pos = i * format.getVertexSize() + format.getOffset(VertexFormatElement.POSITION);
                    double x = data.getFloat(pos) - 150, y = data.getFloat(pos + 4) - 100;
                    assertEquals(i % 4 < 2 ? 53 : 55, Math.hypot(x, y), 1e-4);
                    assertEquals(-Math.PI / 2 + ((i / 4 + (i % 4 == 1 || i % 4 == 2 ? 1 : 0)) / 12.0 - 0.5)
                            * SPAN, Math.atan2(y, x), 1e-5);
                    int c = i * format.getVertexSize() + format.getOffset(VertexFormatElement.COLOR);
                    assertEquals(0xFF, data.get(c) & 255);
                    assertEquals(0x42, data.get(c + 1) & 255);
                    assertEquals(0x5A, data.get(c + 2) & 255);
                    assertEquals(230, data.get(c + 3) & 255);
                }
            }
        }
    }

    @Test
    void bothRingsMoveOutTogetherWithSpaceForTheStatusBarAndPortrait() {
        for (int side : new int[]{64, 180, 200, 233, 234, 240, 270, 320, 360, 381, 382, 400, 540, 1080}) {
            assertTrue(innerRadius(side) >= side * 0.27 - 1e-8);
            assertTrue(outerRadius(side) <= side * 0.39 + 1e-8);
            assertEquals(side * 0.05, outerRadius(side) - innerRadius(side), 1e-8);
            if (side >= 240) assertTrue(side * 0.5 - outerRadius(side) >= 42 - 1e-8);
            if (side >= 382) assertEquals(side * 0.34, innerRadius(side), 1e-8);
        }
        assertEquals(66, innerRadius(240), 1e-8);
        assertEquals(78, outerRadius(240), 1e-8);
        assertEquals(120, innerRadius(360), 1e-8);
        assertEquals(138, outerRadius(360), 1e-8);
        var aim = frame(new ThreatMotion(), 0, List.of(aim(20, FRONT.negate())));
        var edge = AimProjection.place(0, 1, true, 640, 360);
        assertSame(edge, Plan.EMPTY.arrow(edge, 640, 360));
        assertTrue(aim.arrow(edge, 640, 360).y() - 180 - 8.5 > innerRadius(360) + 3);
    }

    @Test
    void fullBandSharesEdgesAndLeavesRoomForLockedTargetsAtEveryScale() {
        var motion = new ThreatMotion();
        var shot = shot(7, SHOT, Phase.BLAST, 3, FRONT);
        frame(motion, 0, shot);
        var peak = frame(motion, 48, shot);
        for (int side : List.of(180, 240, 270, 360, 540, 1080)) {
            double width = Math.clamp(side / 140.0, 2, 3);
            var slices = new ArrayList<double[]>();
            mesh(peak, side, (a, b, x, y, c, d) -> {
                assertTrue(y > x);
                if (a < -Math.PI / 2 && b >= -Math.PI / 2) slices.add(new double[]{x, y});
            });
            assertEquals(3, slices.size());
            assertEquals(width * 2, slices.getFirst()[1] - slices.getFirst()[0], 1e-6);
            assertEquals(slices.getFirst()[1], slices.get(1)[0]);
            assertEquals(slices.get(1)[1], slices.getLast()[0]);
            assertEquals(outerRadius(side) + width / 2, slices.getLast()[1], 1e-6);
            var arrow = peak.arrow(AimProjection.place(0, 1, true, 2 * side, side), 2 * side, side);
            assertTrue(arrow.y() - side / 2.0 - 8.5 > slices.getLast()[1]);
        }
    }
    @Test
    void rapidFireStartsAtTheExistingSizeAndPriorityIgnoresAnimatedSpan() {
        var motion = new ThreatMotion();
        var first = shot(1, SHOT, Phase.DIRECT, 8, FRONT);
        frame(motion, 0, first);
        var next = new Burst(new UUID(20, 22), SHOOTER, 5, 20, FRONT);
        var second = shot(2, next, Phase.DIRECT, 7, FRONT);
        assertEquals(0.875, frame(motion, 24, first, second).inner().getFirst().kick());
        var peak = frame(motion, 72, first, second);
        assertEquals(1, peak.inner().getFirst().kick());
        assertEquals(second.uuid(), peak.waves().getFirst().id());
        var adjacent = shot(3, null, Phase.DIRECT, 8, FRONT.rotateY((float) Math.toRadians(16.1)));
        var pair = frame(motion, 72, second, adjacent);
        assertEquals(2, pair.inner().size());
        assertEquals(2, pair.waves().size());
        var intervals = new java.util.HashMap<Double, Double>();
        mesh(pair, 400, (a, b, x, y, c, d) -> {
            assertTrue(x >= intervals.getOrDefault(a, 0.0));
            intervals.put(a, y);
        });
    }

    @Test
    void trackedThreatSurvivesTheOldAttackLifetimeAndChangingCamera() {
        var motion = new ThreatMotion();
        for (int t = 0; t <= 35; t++) {
            var shot = new Flight(new UUID(70, 1), 1, Kind.FIREBALL, null, source("ghast"), FRONT, Phase.BLAST, 40 - t, t);
            double yaw = Math.toRadians(170 + t);
            var frame = motion.sample(5, t, 0.5f, 50L * t, d -> delta(Math.atan2(d.z, d.x) + yaw),
                    Vec3d.ZERO, List.of(), List.of(shot), List.of());
            var arc = frame.inner().getFirst();
            assertEquals(delta(yaw - Math.PI / 2), arc.angle(), 1e-7);
            assertEquals(0, arc.kick());
            assertEquals(t >= 24, !frame.waves().isEmpty());
        }
    }

    @Test
    void unrelatedAimAndWeakFeedbackNeverReplaceAnUnexpandedDanger() {
        var motion = new ThreatMotion();
        var far = shot(2, null, Phase.DIRECT, 24, FRONT);
        var miss = shot(1, SHOT, Phase.MISS, 0, FRONT);
        var aim = List.of(aim(20, FRONT));
        assertEquals(far.uuid(), frame(motion, 0, aim, miss, far).inner().getFirst().id());
        assertEquals(SHOOTER, frame(motion, 32, aim, miss).inner().getFirst().id());
        var fading = List.of(aim(16, FRONT));
        var cancel = frame(motion, 50, fading).inner().getFirst();
        assertEquals(YELLOW, cancel.color() & 0xffffff);
        assertTrue((cancel.color() >>> 24) < 230);
        assertEquals(0, cancel.kick());
    }
    @Test
    void longDisplayGapWithinOneVolleyCannotCreateASecondKick() {
        var motion = new ThreatMotion();
        frame(motion, 0, shot(1, SHOT, Phase.DIRECT, 8, FRONT));
        assertEquals(Plan.EMPTY, frame(motion, 500));
        assertEquals(Plan.EMPTY, frame(motion, 600));
        var second = shot(2, SHOT, Phase.DIRECT, 7, FRONT);
        frame(motion, 700, second);
        assertEquals(0, frame(motion, 748, second).inner().getFirst().kick());
    }
    static Cue preparation(Vec3d direction, Basis basis, float fraction) {
        return new Cue(source("skeleton"), direction, direction, 20, -100, -100, -100,
                new Charge(1, basis, fraction, fraction));
    }

    @Test
    void advancingBoundaryIsExactInBothDirectionsEvenAcrossTheSeam() {
        for (var basis : List.of(Basis.OBSERVED, Basis.INTERVAL)) {
            for (var angle : new double[]{-Math.PI / 2, Math.PI / 2, -Math.PI + 0.025, Math.PI - 0.025, 0}) {
                var point = new Vec3d(Math.cos(angle), 0, Math.sin(angle));
                for (var q : new float[]{0, 0.004f, 0.25f, 0.419f, 0.5f, 0.999f, 1}) {
                    var plan = frame(new ThreatMotion(), 0, List.of(preparation(point, basis, q)));
                    assertEquals(1, plan.inner().size());
                    assertTrue(plan.waves().isEmpty());
                    assertEquals(0, plan.inner().getFirst().kick());
                    double[] lengths = new double[2];
                    mesh(plan, 480, (a, b, inner, outer, start, end) -> {
                        assertEquals(start, end);
                        assertEquals(230, start >>> 24);
                        double u = delta((a + b) / 2 - angle) / SPAN + 0.5;
                        boolean filled = (basis == Basis.OBSERVED ? u : 1 - u) < q;
                        assertEquals(filled ? 0xFF7043 : YELLOW, start & 0xffffff);
                        lengths[filled ? 1 : 0] += b - a;
                    });
                    assertEquals(SPAN, lengths[0] + lengths[1], 1e-10);
                    assertEquals(q * SPAN, lengths[1], 1e-10);
                }
            }
        }
    }

    @Test
    void chargeInterpolatesWithTheFrameAndDropsImmediatelyOnCancellation() {
        var motion = new ThreatMotion();
        var charge = new Charge(5, Basis.INTERVAL, 0.25f, 0.75f);
        var cue = new Cue(source("blaze"), FRONT, FRONT, 20, -100, -100, -100, charge);
        for (float partial : new float[]{0, 0.3f, 0.5f, 1}) {
            var plan = motion.sample(1, 20, partial, 10, d -> 0, Vec3d.ZERO, List.of(cue), List.of(), List.of());
            var sweep = plan.inner().getFirst().sweep();
            assertTrue(sweep.reverse());
            assertEquals(charge.amount(partial), sweep.fraction());
        }
        var canceled = motion.sample(1, 21, 0, 50, d -> 0, Vec3d.ZERO, List.of(cue), List.of(), List.of());
        assertNull(canceled.inner().getFirst().sweep());
        assertEquals(YELLOW, canceled.inner().getFirst().color() & 0xffffff);
        assertEquals(0, canceled.inner().getFirst().kick());
        assertNull(frame(motion, 75, List.of(aim(20, FRONT))).inner().getFirst().sweep());
        assertNull(frame(motion, 100, List.of(preparation(FRONT, Basis.UNKNOWN, 0))).inner().getFirst().sweep());
    }

    @Test
    void aConfirmedExplosionOrBeamPopsOnlyOnceWithoutAProjectile() {
        var motion = new ThreatMotion();
        var ready = List.of(preparation(FRONT, Basis.OBSERVED, 1));
        var first = frame(motion, 0, ready).inner().getFirst();
        assertEquals(0xE6FF7043, first.tint(first.angle()));
        var impact = new Impact(source("creeper"), FRONT, 20);
        for (long t : new long[]{0, 24, 48, 96, 144, 150, 240}) {
            var plan = motion.sample(1, 20 + (int) t / 50, 0, t, d -> Math.atan2(d.z, d.x), Vec3d.ZERO,
                    List.of(), List.of(), List.of(impact));
            var arc = plan.inner().getFirst();
            assertEquals(1, plan.inner().size());
            assertTrue(plan.waves().isEmpty());
            assertNull(arc.sweep());
            assertEquals(RED, arc.color() & 0xffffff);
            if (t <= 48) assertEquals(255, arc.color() >>> 24);
            if (t == 48) assertEquals(1, arc.kick());
            if (t >= 144) assertEquals(0, arc.kick());
        }
    }

    @Test
    void nextPreparationPreservesTheOutgoingFireballsCountdown() {
        var motion = new ThreatMotion();
        var old = shot(1, null, Phase.BLAST, 8, FRONT);
        var next = List.of(preparation(FRONT, Basis.INTERVAL, 0.5f));
        var plan = frame(motion, 100, next, old);
        assertTrue(plan.inner().getFirst().sweep().reverse());
        assertEquals(0.5, plan.inner().getFirst().sweep().fraction());
        assertEquals(old.uuid(), plan.waves().getFirst().id());
        assertEquals(8.0 / 11, plan.waves().getFirst().wave().progress());
        assertEquals(AMBER, plan.waves().getFirst().wave().rgb());
    }
}
