package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimAssist;
import com.oneswap.core.AimGuide;
import com.oneswap.core.ArrowAim;
import com.oneswap.core.CombatScene;
import com.oneswap.core.CombatScene.Mark;
import com.oneswap.core.ProjectileForecast.Prediction;
import com.oneswap.core.TargetLock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

/** 世界标记与 HUD 共享本帧的实体身份、插值位置和提示状态。 */
record CombatFrame(CombatScene scene, CombatScene old, float progress, AimProjection.World world,
                   AimMotion.Frame aim, int color, ArrowAim priorTarget, List<Target> targets, List<Projectile> projectiles) {
    record Target(Mark mark, Vec3d center, Vec3d predicted, AimAssist.Mode assist, boolean locked) {}
    record Projectile(Prediction shot, Prediction prior, Vec3d position, boolean whole, boolean warn) {}

    static CombatFrame capture(MinecraftClient mc, CombatScene scene, float progress, AimProjection.World world,
                               AimMotion motion) {
        var cfg = OneSwapConfig.get();
        var old = AimGuide.previous();
        var prompt = scene.visiblePrompt(mc, cfg);
        var previous = old == null ? null : old.prompt();
        var aim = motion.sample(prompt, prompt != null && prompt.blendsFrom(previous) ? previous : null,
                progress, cfg.aimSmoothing, System.nanoTime());
        int color = aim == null ? 0 : AimStyle.color(prompt, old, progress);
        var priorTarget = scene.priorTarget(old);
        var assist = AimAssist.active(mc, cfg) ? scene.assist() : null;
        var targets = new ArrayList<Target>(scene.marks().size());
        for (var mark : scene.marks()) {
            var entity = mc.world.getEntityById(mark.id());
            if (!mark.shown(cfg) || !mark.matches(mc, entity)) continue;
            var center = entity.getBoundingBox().getCenter().add(entity.getLerpedPos(progress).subtract(entity.getEntityPos()));
            var mode = assist == null ? null : mark.details().assist();
            var prior = old == null || mark.details().primary() && priorTarget == null ? null : old.byId().get(mark.id());
            var point = cfg.arrowGuide && cfg.targetTrail
                    ? prediction(mark, prior, progress) : null;
            boolean locked = mark.details().locked() && TargetLock.contains(mark.uuid());
            targets.add(new Target(mark, center, point, mode, locked));
        }
        var projectiles = new ArrayList<Projectile>(scene.projectiles().size());
        for (var p : scene.projectiles().values()) {
            boolean whole = p.showPath(cfg), warn = cfg.dangerWarning && p.danger();
            if (!whole && !warn) continue;
            var position = p.position(mc, progress);
            if (position == null) continue;
            var prior = old == null ? null : old.projectiles().get(p.uuid());
            projectiles.add(new Projectile(p, prior, position, whole, warn));
        }
        return new CombatFrame(scene, old, progress, world, aim, color, priorTarget, List.copyOf(targets), List.copyOf(projectiles));
    }

    static Vec3d prediction(Mark mark, Mark prior, float progress) {
        Vec3d point = mark.details().predicted();
        if (point == null || prior == null || prior.details().primary() != mark.details().primary()
                || !prior.uuid().equals(mark.uuid())) return point;
        var from = prior.details().predicted();
        return from == null || from.squaredDistanceTo(point) >= 4 ? point : from.lerp(point, progress);
    }
}
