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

/** 每刻只计算一条准星弹道。选敌后最多构建一次完整评分网格，次目标共用选敌阶段的中心解。 */
final class RangedIntent {
    record Result(AimGuide.Snapshot prompt, ProjectilePath.Trace trace, Map<UUID, CombatScene.Guide> guides) {}

    private final AimFocus focus = new AimFocus();
    private final SecondaryAim secondary = new SecondaryAim();
    private RangedShot.Weapon weapon;

    UUID focused() {
        return focus.state() == AimFocus.State.LOST ? null : focus.current();
    }

    UUID priority(MinecraftClient mc, UUID lock) {
        if (focus.current() != null && !TargetScan.eligible(mc, mc.world.getEntity(focus.current()))) reset();
        return lock == null ? focus.current() : lock;
    }

    void reset() {
        focus.reset();
        secondary.clear();
        weapon = null;
    }

    Result update(MinecraftClient mc, OneSwapConfig cfg, List<TargetScan.Candidate> candidates, UUID lock,
                  RangedShot shot, boolean aiming, CombatScene current, HudBudget budget) {
        if (shot == null || !aiming || shot.weapon() != weapon) reset();
        if (shot == null) return new Result(null, ProjectilePath.Trace.EMPTY, Map.of());
        int tick = mc.player.age;
        var memory = AttackMemory.INSTANCE;
        Set<UUID> displayed = weapon == null || current == null ? Set.of() : current.guides().keySet();
        var pool = aiming ? focus.shortlist(candidates, lock, memory, tick, displayed) : List.<TargetScan.Candidate>of();
        var ids = pool.stream().map(TargetScan.Candidate::id).collect(Collectors.toSet());
        var projectile = shot.projectile();
        var trace = ProjectilePath.trace(mc, projectile, cfg.projectileTrail, ids);
        if (!aiming) return new Result(null, trace, Map.of());
        var solutions = secondary.solve(mc, shot, pool);
        ArrowAim last = weapon == null || current == null || current.prompt() == null ? null : current.prompt().shot();
        weapon = shot.weapon();
        var input = new AimFocus.Observation(mc.player.getEyePos(), mc.player.getRotationVector(),
                shot.charge(), solutions, trace, last);
        var selected = focus.select(pool, lock, input, memory, tick, displayed, budget.secondary(cfg.secondaryCount));
        var prompt = selected.main() == null || projectile.speed() <= 0 ? null
                : primary(mc, cfg, shot, selected.main().entity());
        var guides = new HashMap<UUID, CombatScene.Guide>();
        for (var other : selected.others()) {
            var result = solutions.get(other.id());
            if (!Targeting.open(mc, input.eye(), result.point())
                    || !result.clear(projectile, ProjectilePath.ranged(mc, other.entity(), false))) continue;
            var e = other.entity();
            var motion = TargetTrack.motion(mc, e);
            var hit = new ArrowBallistics.Solution(result.direction(), result.ticks());
            var model = AimModel.of(projectile, hit, e.getWidth(), e.getHeight(), false, motion,
                    motion.velocity().multiply(result.ticks()));
            guides.put(other.id(), new CombatScene.Guide(result.point(), AimSolution.center(model), guides.size()));
        }
        return new Result(prompt, trace, Map.copyOf(guides));
    }

    private static AimGuide.Snapshot primary(MinecraftClient mc, OneSwapConfig cfg, RangedShot shot, LivingEntity entity) {
        var target = TargetTrack.get(mc, entity);
        var arrow = shot.projectile();
        var hit = arrow.solve(target::center);
        if (hit == null) return null;
        var model = AimModel.of(arrow, hit, target);
        var clear = ProjectilePath.ranged(mc, entity, true);
        var solution = AimSolution.solve(model, arrow, hit, target, clear);
        if (solution == null) return null;
        var aim = ArrowAim.predict(mc, cfg, shot, entity, target, hit.ticks(), solution, clear);
        return AimGuide.ranged(cfg, aim, () -> {
            boolean blocking = entity.isBlocking() && entity.getRotationVector().dotProduct(hit.direction()) < 0;
            return AimField.compute(shot, model, hit, blocking, clear);
        });
    }
}
