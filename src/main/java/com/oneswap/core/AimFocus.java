package com.oneswap.core;

import com.oneswap.core.TargetScan.Candidate;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 只对可见候选判断攻击意图。触发、预计命中和跟随对象各自独立。 */
final class AimFocus {
    enum State { SEARCH, CONFIRM, TRACK, STEADY, LOCKED, LOST }

    private record Ranked(Candidate target, double score, double error, boolean aligned, boolean closing) {}
    record Observation(Vec3d eye, Vec3d look, double power, Map<UUID, SecondaryAim.Solution> solutions,
                       ProjectilePath.Trace trace, ArrowAim previous) {}
    record Selection(Candidate main, List<Candidate> others) {}
    private record Sample(Vec3d look, Map<UUID, SecondaryAim.Solution> solutions) {}

    private final ArrayDeque<Sample> history = new ArrayDeque<>();
    private UUID current;
    private UUID challenger;
    private State state = State.SEARCH;
    private int streak;
    private int following;
    private int missing;

    State state() { return state; }
    UUID current() { return current; }

    void reset() {
        transition(null, State.SEARCH);
        history.clear();
    }

    private void transition(UUID id, State next) {
        current = id;
        state = next;
        following = streak = missing = 0;
        challenger = null;
    }

    List<Candidate> shortlist(List<Candidate> all, Set<UUID> locks, AttackMemory memory, int tick, Set<UUID> displayed) {
        return all.stream().filter(a -> a.visible() && a.enemy())
                .filter(a -> locks.contains(a.id()) || a.id().equals(current) || a.hovered()
                        || a.angle() <= 22 && (a.automatic() || memory.strength(a.id(), tick) > 0 || displayed.contains(a.id())))
                .sorted(Comparator.comparingInt((Candidate a) -> locks.contains(a.id()) ? 0
                                : a.id().equals(current) ? 1 : a.hovered() ? 2 : 3)
                        .thenComparingDouble(a -> locks.contains(a.id()) ? a.angle()
                                : a.angle() - memory.strength(a.id(), tick) * 8
                                - (a.red() ? 3 : 0) - (displayed.contains(a.id()) ? 2 : 0))
                        .thenComparing(Candidate::id))
                .limit(8).toList();
    }

    Selection select(List<Candidate> candidates, UUID lock, Observation observation, AttackMemory memory,
                     int tick, Set<UUID> displayed, int limit) {
        var look = observation.look;
        var solutions = observation.solutions;
        if (state == State.LOCKED && !current.equals(lock)) reset();
        boolean flick = !history.isEmpty() && angle(look, history.getLast().look) >= 12;
        var ranked = new ArrayList<Ranked>();
        boolean departed = false;
        for (var a : candidates) {
            if (!a.visible() || !a.enemy()) continue;
            var result = rank(a, observation, memory.strength(a.id(), tick));
            if (a.id().equals(lock) || result.error <= (a.id().equals(current) ? 27 : 22)) {
                ranked.add(result);
            } else if (a.id().equals(current)) {
                departed = true;
            }
        }
        if (departed) transition(null, State.SEARCH);
        ranked.sort(Comparator.comparingDouble(Ranked::score).reversed().thenComparing(r -> r.target.id()));
        Candidate main = decide(ranked, lock, flick);
        if (history.size() == 4) history.removeFirst();
        history.addLast(new Sample(look, Map.copyOf(solutions)));
        var others = ranked.stream().filter(r -> r.target != main && solutions.containsKey(r.target.id()))
                .sorted(Comparator.comparingInt((Ranked r) -> r.target.id().equals(challenger) ? 0 : 1)
                        .thenComparingDouble(r -> -r.score - (displayed.contains(r.target.id()) ? 3 : 0)))
                .limit(limit).map(Ranked::target).toList();
        return new Selection(main, others);
    }

    private Ranked rank(Candidate a, Observation input, double memory) {
        var solution = input.solutions.get(a.id());
        var previous = input.previous;
        var look = input.look;
        boolean held = a.id().equals(current);
        boolean tracked = held && previous != null && a.id().equals(previous.target());
        Vec3d direction = solution == null ? null : solution.direction();
        double error = a.angle();
        if (tracked) {
            Vec3d last = previous.solution().direction();
            if (direction == null || angle(look, last) < angle(look, direction)) direction = last;
            error = Math.min(error, angle(look, previous.impact().subtract(input.eye).normalize()));
        }
        double aim = direction == null ? 180 : angle(look, direction);
        double width = Math.clamp(Math.toDegrees(Math.atan2(0.45, a.distance())), 0.65, 4);
        double trend = 0;
        if (!history.isEmpty() && direction != null) {
            Sample start = history.getFirst();
            double gain = angle(start.look, direction) - aim;
            double speed = angle(history.getLast().look, look);
            trend = unit(gain / 4) * unit(1 - aim / 14);
            var old = start.solutions.get(a.id());
            if (old != null && aim < width * 2 && angle(start.look, look) > 0.4) {
                double residual = look.subtract(start.look).distanceTo(direction.subtract(old.direction()));
                trend = Math.max(trend, unit(1 - residual / 0.04));
            }
            if (speed < 0.6 && aim < width) trend = Math.max(trend, 0.65);
        }
        boolean hit = input.trace.hit() != null && a.id().equals(input.trace.hit().entity());
        var closest = input.trace.approaches().get(a.id());
        double proximity = hit ? 1 : closest == null ? 0 : unit(1 - closest.distance() / (0.65 + a.distance() * 0.012));
        double confidence = unit((input.power - 0.1) / 0.65);
        double sight = a.hovered() ? 1 : 0.8 * unit(1 - a.angle() / 22);
        double intent = direction == null ? 0 : unit(1 - aim / (width + 5));
        double score = (10 + 35 * (1 - confidence)) * sight + (10 + 15 * confidence) * intent
                + (5 + 20 * confidence) * proximity + 15 * trend + 10 * memory
                + (held ? 10 : 0) + (a.manual() ? 5 : a.red() ? 4 : a.automatic() ? 1 : 0);
        return new Ranked(a, score, Math.min(error, aim), hit || aim <= width, trend > 0.35);
    }

    private Candidate decide(List<Ranked> ranked, UUID lock, boolean flick) {
        if (lock != null) {
            transition(lock, State.LOCKED);
            return find(ranked, lock);
        }
        Ranked best = ranked.isEmpty() ? null : ranked.getFirst();
        Ranked held = null;
        for (var r : ranked) if (r.target.id().equals(current)) held = r;
        if (current != null && held == null) {
            if (!flick && ++missing <= 10) {
                state = State.LOST;
                challenger = null;
                streak = 0;
                return null;
            }
            transition(null, State.SEARCH);
        }
        if (held == null) {
            if (best == null) {
                transition(null, State.SEARCH);
                return null;
            }
            if (!best.target.hovered() && !best.aligned && !flick && !wins(best, 2)) {
                state = State.CONFIRM;
                return null;
            }
            transition(best.target.id(), State.TRACK);
            return best.target;
        }
        missing = 0;
        following++;
        boolean steady = !flick && following >= 3 && (held.aligned || held.closing);
        state = steady ? State.STEADY : State.TRACK;
        double margin = flick ? 5 : steady ? 30 : 15;
        int ticks = flick ? 1 : steady ? 5 : 3;
        if (best != held && best.score >= held.score + margin) {
            if (wins(best, ticks)) {
                transition(best.target.id(), State.TRACK);
                return best.target;
            }
        } else {
            challenger = null;
            streak = 0;
        }
        return held.target;
    }

    private static Candidate find(List<Ranked> ranked, UUID id) {
        for (var r : ranked) if (r.target.id().equals(id)) return r.target;
        return null;
    }

    private boolean wins(Ranked candidate, int ticks) {
        UUID id = candidate.target.id();
        streak = id.equals(challenger) ? streak + 1 : 1;
        challenger = id;
        return streak >= ticks;
    }

    private static double unit(double value) { return Math.clamp(value, 0, 1); }

    private static double angle(Vec3d look, Vec3d direction) {
        return Math.toDegrees(Math.acos(Math.clamp(look.dotProduct(direction), -1, 1)));
    }
}
