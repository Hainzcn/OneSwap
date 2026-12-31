package com.oneswap.gui;

import com.oneswap.core.ThreatAwareness.Burst;
import com.oneswap.core.ThreatAwareness.Cue;
import com.oneswap.core.ThreatAwareness.Flight;
import com.oneswap.core.ThreatAwareness.Impact;
import com.oneswap.core.ThreatAwareness.Phase;
import com.oneswap.gui.ThreatArcs.Arc;
import com.oneswap.gui.ThreatArcs.Plan;
import com.oneswap.gui.ThreatArcs.Priority;
import com.oneswap.gui.ThreatArcs.Wave;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.ToDoubleFunction;

import static com.oneswap.gui.ThreatArcs.*;

/** 毫秒时钟只驱动出手与消退。推进始终使用本次首碰的剩余刻数。 */
final class ThreatMotion {
    static final int PEAK_MS = 48;
    static final int SETTLE_MS = 144;
    private static final int TINT_MS = 36;

    private record Aim(int id, Vec3d direction) {}
    private record Kick(UUID leader, int tick, long start, Vec3d anchor, double initial) {
        private double recovery(long now) {
            return smooth((now - start - PEAK_MS) / (double) (SETTLE_MS - PEAK_MS));
        }

        double opacity(long now, double target) {
            return 1 - (1 - target) * recovery(now);
        }

        double angle(ToDoubleFunction<Vec3d> bearing, double target, long now) {
            if (anchor == null || now - start >= SETTLE_MS) return target;
            return turn(bearing.applyAsDouble(anchor), target, recovery(now));
        }

        double amount(long now) {
            long age = now - start;
            if (age < PEAK_MS) return 1 - (1 - initial) * Math.pow(1 - age / (double) PEAK_MS, 3);
            return 1 - recovery(now);
        }
    }

    private final Map<UUID, Aim> aims = new HashMap<>();
    private final Map<UUID, Kick> volleys = new HashMap<>();
    private final Map<UUID, Track> tracks = new HashMap<>();
    private Plan last = Plan.EMPTY;
    private long session = -1;
    private long pausedAt = -1;
    private long paused;

    void reset() {
        last = Plan.EMPTY;
        tracks.clear();
        aims.clear();
        volleys.clear();
        pausedAt = -1;
        paused = 0;
    }

    void pause(long now) {
        if (pausedAt < 0) pausedAt = now;
    }

    private long resume(long now) {
        if (pausedAt >= 0) paused += now - pausedAt;
        pausedAt = -1;
        return now - paused;
    }

    static double smooth(double value) {
        double u = Math.clamp(value, 0, 1);
        return u * u * (3 - 2 * u);
    }

    static double progress(double remaining) {
        return Math.clamp((16 - remaining) / 11, 0, 1);
    }

    private static int tint(Phase phase) {
        return switch (phase) {
            case MISS -> ORANGE;
            case BLAST -> AMBER;
            default -> RED;
        };
    }

    private static int blend(int from, int to, double t) {
        int result = 0;
        for (int bit = 0; bit <= 16; bit += 8) {
            int a = from >> bit & 255, b = to >> bit & 255;
            result |= (int) Math.round(a + (b - a) * t) << bit;
        }
        return result;
    }

    static double turn(double start, double end, double t) {
        return delta(start + delta(end - start) * t);
    }

    private Kick kick(Burst burst, UUID leader, int tick, long now, Vec3d observer) {
        if (burst == null || tick < burst.tick()) return null;
        var prior = volleys.get(burst.volley());
        if (prior != null && prior.tick == burst.tick()) return prior.leader.equals(leader) ? prior : null;
        if (tick - burst.tick() > 2) return null;
        var aim = aims.get(burst.shooter());
        var anchor = burst.anchor() == null ? null : aim != null && aim.id == burst.shooterId()
                ? aim.direction : burst.anchor().subtract(observer);
        double initial = 0;
        for (var previous : tracks.values()) {
            if (previous.kick != null && previous.shooter.equals(burst.shooter())) {
                initial = Math.max(initial, previous.kick.amount(now));
            }
        }
        var next = new Kick(leader, burst.tick(), now, anchor, initial);
        volleys.put(burst.volley(), next);
        return next;
    }

    private static final class Track {
        final int id;
        final UUID shooter;
        final Kick kick;
        Phase phase;
        long entered;
        long change;
        int from;
        Wave visible;
        Wave residue;
        Vec3d direction;
        Vec3d before;
        Vec3d settled;
        int tick;

        Track(Flight flight, Kick kick, long now) {
            id = flight.id();
            shooter = flight.burst() == null ? null : flight.burst().shooter();
            this.kick = kick;
            phase = flight.phase();
            entered = now;
            change = kick == null ? now - TINT_MS : kick.start + PEAK_MS;
            from = kick == null ? tint(phase) : RED;
            direction = before = flight.direction();
            tick = flight.sampled();
        }

        int current(long now) {
            return blend(from, tint(phase), smooth((now - change) / (double) TINT_MS));
        }

        void update(Flight shot, long now) {
            if (phase != shot.phase()) {
                residue = phase.danger() ? visible : null;
                if (residue != null) before = direction = settled;
                from = current(now);
                phase = shot.phase();
                entered = now;
                change = kick == null ? now : Math.max(now, kick.start + PEAK_MS);
            }
            if (tick != shot.sampled() && phase != Phase.RESOLVED && !(phase == Phase.MISS && now - entered < 80)) {
                before = tick + 1 == shot.sampled() ? direction : shot.direction();
                direction = shot.direction();
                tick = shot.sampled();
            }
        }

        Wave wave(double p, long age) {
            if (phase.danger()) return p == 0 ? null
                    : new Wave(tint(phase), p, 1, 0.95 * smooth((p - 0.5) * 2), true);
            if (residue == null) return null;
            if (phase == Phase.MISS && age < 80)
                return new Wave(residue.rgb(), residue.progress(), 1 - smooth(age / 80.0), 0, false);
            if (phase == Phase.RESOLVED && residue.outer() > 0 && age < 100)
                return new Wave(residue.rgb(), 0, 0, residue.outer() * (1 - smooth(age / 100.0)), false);
            return null;
        }

        Arc sample(Flight shot, ToDoubleFunction<Vec3d> bearing, float partial, long now) {
            update(shot, now);
            long age = now - entered;
            double remaining = shot.time() - partial;
            double p = phase.danger() ? progress(remaining) : 0;
            Wave wave = wave(p, age);
            long elapsed = kick == null ? Long.MAX_VALUE : now - kick.start;
            double amount = kick == null ? 0 : kick.amount(now);
            double angle = bearing.applyAsDouble(direction);
            if (remaining > 5 && phase != Phase.RESOLVED && !(phase == Phase.MISS && residue != null && age < 80)) {
                angle = turn(bearing.applyAsDouble(before), angle, partial);
                if (kick != null) angle = kick.angle(bearing, angle, now);
            }
            if (phase.danger()) {
                double offset = delta(angle - bearing.applyAsDouble(direction));
                settled = direction.rotateY((float) -offset);
            }
            double opacity = phase == Phase.UNKNOWN ? 0.55 : 0.9;
            if (elapsed < SETTLE_MS) opacity = kick.opacity(now, opacity);
            if (!phase.danger()) opacity *= 1 - smooth((age - 120) / 140.0);
            if (phase == Phase.RESOLVED) opacity = 0;
            if (opacity <= 0 && wave == null) return null;
            Priority rank = !phase.danger() ? Priority.FEEDBACK : p == 0 ? Priority.SOLE_DANGER
                    : elapsed < SETTLE_MS ? Priority.RELEASE : Priority.FLIGHT;
            return new Arc(shot.uuid(), angle, rank, phase.danger() ? remaining : Double.POSITIVE_INFINITY,
                    phase == Phase.DIRECT, color(current(now), opacity), amount, wave, null, shot.source());
        }
    }

    Plan sample(long world, int tick, float partial, long millis, ToDoubleFunction<Vec3d> bearing,
                Vec3d observer, List<Cue> sources, List<Flight> flights, List<Impact> impacts) {
        if (session != world) {
            reset();
            session = world;
        }
        long now = resume(millis);
        volleys.values().removeIf(k -> tick - k.tick > 2 && now - k.start >= SETTLE_MS);
        if (sources.isEmpty() && flights.isEmpty() && impacts.isEmpty() && tracks.isEmpty() && aims.isEmpty()) {
            return last = Plan.EMPTY;
        }
        var choices = new ArrayList<Arc>(sources.size() + flights.size() + impacts.size());
        var live = new HashSet<UUID>();
        for (var flight : flights) {
            var track = tracks.get(flight.uuid());
            if (track != null && track.id == flight.id()) live.add(flight.uuid());
        }
        tracks.keySet().retainAll(live);
        var ordered = flights.stream().sorted(Comparator.comparingDouble(Flight::time)
                .thenComparing(f -> f.phase() != Phase.DIRECT).thenComparing(Flight::uuid)).toList();
        for (var shot : ordered) {
            var track = tracks.get(shot.uuid());
            if (track == null) {
                var reaction = shot.phase() == Phase.RESOLVED ? null : kick(shot.burst(), shot.uuid(), tick, now, observer);
                track = new Track(shot, reaction, now);
                tracks.put(shot.uuid(), track);
            }
            var arc = track.sample(shot, bearing, partial, now);
            if (arc != null) choices.add(arc);
        }
        for (var impact : impacts) {
            var direction = impact.origin().subtract(observer);
            var source = impact.source();
            var burst = new Burst(source.uuid(), source.uuid(), source.id(), impact.tick(), impact.origin());
            var reaction = kick(burst, source.uuid(), tick, now, observer);
            double strength = impact.strength(tick + (double) partial);
            double opacity = reaction == null ? 0.9 : reaction.opacity(now, 0.9);
            double amount = reaction == null ? 0 : reaction.amount(now);
            double angle = bearing.applyAsDouble(direction);
            if (reaction != null) angle = reaction.angle(bearing, angle, now);
            choices.add(new Arc(source.uuid(), angle, strength == 1 ? Priority.RELEASE : Priority.FADE,
                    Double.POSITIVE_INFINITY, false, color(RED, strength * opacity), amount, null, null, source));
        }
        aims.clear();
        for (var cue : sources) {
            var direction = cue.position(tick, partial).subtract(observer);
            double red = cue.attackStrength(tick + (double) partial);
            double yellow = cue.aimStrength(tick + (double) partial);
            if (red == 0 && yellow == 0) continue;
            if (yellow > 0) aims.put(cue.source().uuid(), new Aim(cue.source().id(), direction));
            var sweep = Sweep.of(cue.preparation(tick), partial);
            boolean attack = sweep == null && (red == 1 || red > 0 && yellow == 0);
            Priority rank = attack && red == 1 ? Priority.RELEASE : cue.aimed() == tick ? Priority.AIM : Priority.FADE;
            choices.add(new Arc(cue.source().uuid(), bearing.applyAsDouble(direction), rank, Double.POSITIVE_INFINITY,
                    false, color(attack ? RED : YELLOW, 0.9 * (attack ? red : yellow)), 0, null,
                    sweep, cue.source()));
        }
        last = prioritize(choices, last);
        for (var track : tracks.values()) track.visible = null;
        for (var arc : last.waves()) if (arc.danger()) tracks.get(arc.id()).visible = arc.wave();
        return last;
    }
}
