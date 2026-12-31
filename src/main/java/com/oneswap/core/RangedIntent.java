package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 准星首碰独立于推荐方向。候选共用本刻碰撞箱，只有主目标构建完整评分网格。 */
final class RangedIntent {
    record Result(AimGuide.Snapshot prompt, ProjectilePath.Trace trace, Map<UUID, CombatScene.Guide> guides) {}

    private final AimFocus focus = new AimFocus();
    private final SecondaryAim secondary = new SecondaryAim();
    private RangedShot.Weapon weapon;

    UUID focused() {
        return focus.state() == AimFocus.State.LOST ? null : focus.current();
    }

    UUID priority(MinecraftClient mc) {
        if (focus.current() != null && (!(mc.world.getEntity(focus.current()) instanceof LivingEntity entity)
                || !TargetScan.eligible(mc, entity) || !MarkerPolicy.allowed(mc, entity, TargetLock.contains(focus.current())))) reset();
        return focus.current();
    }

    void reset() {
        focus.reset();
        secondary.clear();
        weapon = null;
    }

    Result update(MinecraftClient mc, OneSwapConfig cfg, List<TargetScan.Candidate> candidates, Set<UUID> locks,
                  RangedShot shot, boolean showGuides, LivingEntity bowTarget, CombatScene current, HudBudget budget) {
        boolean aiming = showGuides && bowTarget == null;
        if (shot == null || !aiming || shot.weapon() != weapon) reset();
        if (shot == null) return new Result(null, ProjectilePath.Trace.EMPTY, Map.of());
        int tick = mc.player.age;
        var memory = AttackMemory.INSTANCE;
        Set<UUID> displayed = weapon == null || current == null ? Set.of() : current.guides().keySet();
        var pool = aiming ? focus.shortlist(candidates, locks, memory, tick, displayed) : List.<TargetScan.Candidate>of();
        var ids = pool.stream().map(TargetScan.Candidate::id).collect(Collectors.toSet());
        var projectile = shot.projectile();
        var prediction = bowTarget == null || projectile.speed() <= 0 ? null : AimAssist.bowPrediction(mc, shot, bowTarget);
        var launch = ProjectilePath.Launch.of(mc.player.getRotationVector(),
                bowTarget == null ? null : bowTarget.getUuid(), prediction);
        var estimates = aiming ? secondary.solve(mc, shot, pool) : Map.<UUID, SecondaryAim.Solution>of();
        var bodies = projectile.speed() > 0 ? ProjectilePath.bodies(mc, launch, ids) : List.<ProjectilePath.Body>of();
        var trace = ProjectilePath.trace(mc, projectile, launch.direction(), bodies, cfg.projectileTrail || bowTarget != null,
                ids, ArrowBallistics.MAX_TICKS);
        if (!aiming) return new Result(null, trace, Map.of());
        var solutions = new HashMap<UUID, SecondaryAim.Solution>();
        var eligible = new java.util.ArrayList<TargetScan.Candidate>();
        for (var candidate : pool) {
            var result = estimates.get(candidate.id());
            if (result != null) {
                var first = ProjectilePath.trace(mc, projectile, result.direction(), bodies, false, Set.of(),
                        (int) Math.ceil(result.ticks())).hit();
                if (first != null && first.type() != ProjectilePath.Type.BLOCK && !candidate.id().equals(first.entity())) continue;
                if (first != null && candidate.id().equals(first.entity())) solutions.put(candidate.id(), result);
            }
            eligible.add(candidate);
        }
        ArrowAim last = weapon == null || current == null || current.prompt() == null ? null : current.prompt().shot();
        weapon = shot.weapon();
        var input = new AimFocus.Observation(mc.player.getEyePos(), mc.player.getRotationVector(),
                shot.charge(), solutions, trace, last);
        var selected = focus.select(eligible, locks, input, memory, tick, displayed, budget.secondary(cfg.secondaryCount));
        var prompt = selected.main() == null || projectile.speed() <= 0 ? null
                : primary(mc, cfg, shot, selected.main().entity());
        var guides = new HashMap<UUID, CombatScene.Guide>();
        for (var other : selected.others()) {
            var result = solutions.get(other.id());
            if (!Targeting.open(mc, input.eye(), result.point())) continue;
            var e = other.entity();
            var motion = TargetTrack.motion(mc, e);
            var hit = new ArrowBallistics.Solution(result.direction(), result.ticks());
            var model = AimModel.of(projectile, hit, e.getWidth(), e.getHeight(), !e.isOnGround(), motion,
                    result.point().subtract(motion.position().add(0, e.getHeight() / 2, 0)));
            guides.put(other.id(), new CombatScene.Guide(result.point(), AimSolution.center(model), guides.size()));
        }
        return new Result(prompt, trace, Map.copyOf(guides));
    }

    private static AimGuide.Snapshot primary(MinecraftClient mc, OneSwapConfig cfg, RangedShot shot, LivingEntity entity) {
        var clear = ProjectilePath.ranged(mc, entity, true);
        var result = ArrowAim.solve(mc, shot, entity, clear);
        if (result == null) return null;
        var hit = result.hit();
        var aim = ArrowAim.predict(mc, cfg, shot, entity, result.target(), hit.ticks(), result.solution(), clear);
        return AimGuide.ranged(cfg, aim, () -> {
            boolean blocking = entity.isBlocking() && entity.getRotationVector().dotProduct(hit.direction()) < 0;
            return AimField.compute(shot, result.model(), hit, blocking, clear);
        });
    }
}
