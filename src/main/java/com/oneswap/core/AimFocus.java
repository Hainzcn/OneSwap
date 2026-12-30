package com.oneswap.core;

import com.oneswap.core.TargetScan.Candidate;
import net.minecraft.util.math.Vec3d;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** 直接指向立即生效。非直接切换需要同一候选持续领先，丢失视线不保留旧解。 */
final class AimFocus {
    private UUID current;
    private UUID challenger;
    private int streak;

    UUID current() { return current; }

    Candidate select(List<Candidate> candidates, Vec3d eye, Vec3d look, ArrowAim previous) {
        Candidate held = null;
        Candidate best = null;
        double holdAngle = 180;
        for (var a : candidates) {
            if (!a.enemy() || !a.visible()) continue;
            if (a.hovered()) {
                choose(a.id(), null);
                return a;
            }
            if (a.id().equals(current)) {
                holdAngle = a.angle();
                if (previous != null && a.id().equals(previous.target())) {
                    holdAngle = Math.min(holdAngle, angle(look, previous.field().recommendation()));
                    holdAngle = Math.min(holdAngle, angle(look, previous.impact().subtract(eye).normalize()));
                }
                if (holdAngle <= 27) held = a;
            }
            if (a.automatic() && a.angle() <= 22 && (best == null || score(a) < score(best))) best = a;
        }
        UUID winner = choose(held == null ? null : current,
                best != null && (held == null || score(best) + 3 < holdAngle + bonus(held)) ? best.id() : null);
        return best != null && best.id().equals(winner) ? best : held;
    }

    private static double angle(Vec3d look, Vec3d direction) {
        return Math.toDegrees(Math.acos(Math.clamp(look.dotProduct(direction), -1, 1)));
    }

    private static double score(Candidate a) { return a.angle() + bonus(a); }
    private static double bonus(Candidate a) { return a.manual() ? -16 : a.red() ? -8 : 0; }

    UUID choose(UUID held, UUID better) {
        if (held == null || better == null) {
            current = held == null ? better : held;
            challenger = null;
            streak = 0;
        } else {
            streak = better.equals(challenger) ? streak + 1 : 1;
            challenger = better;
            current = streak >= 3 ? better : held;
        }
        return current;
    }

    List<Candidate> secondary(List<Candidate> candidates, SecondaryAim active, int limit) {
        if (limit == 0) return List.of();
        return candidates.stream().filter(a -> a.visible() && a.enemy() && !a.id().equals(current)
                        && (a.hovered() || a.red() || a.automatic() && a.angle() <= 22))
                .sorted(Comparator.comparingInt((Candidate a) -> a.hovered() ? 0 : a.red() ? 1 : 2)
                        .thenComparingDouble(a -> a.angle() - (active.tracking(a.id()) ? 3 : 0))
                        .thenComparing(Candidate::id))
                .limit(limit).toList();
    }
}
