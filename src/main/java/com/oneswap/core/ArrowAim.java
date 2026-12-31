package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/** 预测只在逻辑刻访问世界。出手虚线保存发射方向，目标轨迹保存世界坐标。 */
public record ArrowAim(int entityId, UUID target, RangedShot.Weapon weapon, double charge, double flight, AimSolution solution,
                       boolean snap, Vec3d nextDrawAxis, Vec3d impact,
                       List<Vec3d> releases, List<Vec3d> targetPath) {
    record Prediction(TargetTrack.Forecast target, ArrowBallistics.Solution hit, AimModel model, AimSolution solution) {}

    static Prediction solve(MinecraftClient mc, RangedShot shot, LivingEntity entity, ProjectilePath.Scene scene) {
        var target = TargetTrack.get(mc, entity);
        var arrow = shot.projectile();
        var hit = arrow.solve(target::center);
        if (hit == null) return null;
        var model = AimModel.of(arrow, hit, target);
        var solution = AimSolution.solve(model, hit, target, scene.reaches(arrow, hit.ticks(), entity.getUuid(), 0));
        return solution == null ? null : new Prediction(target, hit, model, solution);
    }

    static ArrowAim predict(MinecraftClient mc, OneSwapConfig cfg, RangedShot shot, LivingEntity entity,
                            TargetTrack.Forecast target, double flight, AimSolution solution,
                            ProjectilePath.Scene scene) {
        List<Vec3d> releases = cfg.aimTrail ? releases(mc, shot, target, scene, entity.getUuid()) : List.of();
        List<Vec3d> movement = cfg.targetTrail ? movement(target, flight,
                b -> Targeting.open(mc, mc.player.getEyePos(), b)) : List.of();
        return new ArrowAim(entity.getId(), entity.getUuid(), shot.weapon(), shot.charge(), flight, solution,
                target.estimate().snap(), nextDrawAxis(shot, target), target.centerAt(flight), releases, movement);
    }

    public boolean bow() {
        return weapon == RangedShot.Weapon.BOW;
    }

    /** 固定射手、目标轨迹和继承速度，只估计下一刻蓄力增加导致的轴向变化。 */
    static Vec3d nextDrawAxis(RangedShot shot, TargetTrack.Forecast target) {
        if (shot.weapon() != RangedShot.Weapon.BOW || shot.charge() >= 1) {
            return null;
        }
        var next = new RangedShot(shot.weapon(), shot.ticks() + 1, shot.power(), shot.origin(), shot.carry());
        var solution = next.projectile().solve(target::center);
        return solution == null ? null : solution.direction();
    }

    public boolean tracksFrom(ArrowAim old) {
        return old != null && entityId == old.entityId && old.target.equals(target) && old.weapon == weapon
                && !snap && (!bow() || charge >= old.charge);
    }

    boolean blendsFrom(ArrowAim old) {
        if (!tracksFrom(old) || solution.sample() != old.solution.sample()) return false;
        Vec3d expected = charge > old.charge && old.nextDrawAxis != null && solution.sample() == 0
                ? old.nextDrawAxis : old.solution.direction();
        return expected.dotProduct(solution.direction()) > 0.995;
    }

    private static List<Vec3d> releases(MinecraftClient mc, RangedShot shot, TargetTrack.Forecast target,
                                        ProjectilePath.Scene scene, UUID id) {
        var shooter = PlayerPath.of(mc);
        List<Vec3d> path = new ArrayList<>();
        for (int wait = 1; wait <= TargetTrack.PREVIEW_TICKS; wait++) {
            var frame = shooter.at(wait);
            if (!frame.reliable()) break;
            if (wait % 2 == 0) {
                var solution = delayed(shot.after(wait, frame), target, wait, scene, id);
                if (solution == null) {
                    break;
                }
                path.add(solution.direction());
            }
        }
        return List.copyOf(path);
    }

    static ArrowBallistics.Solution delayed(RangedShot shot, TargetTrack.Forecast target, int wait,
                                             ProjectilePath.Scene scene, UUID id) {
        ArrowBallistics arrow = shot.projectile();
        var result = arrow.solve(tick -> target.center(wait + tick));
        return result != null && scene.reaches(arrow, result.ticks(), id, wait).test(result.direction()) ? result : null;
    }

    static List<Vec3d> movement(TargetTrack.Forecast target, double ticks, Predicate<Vec3d> visible) {
        var path = new ArrayList<Vec3d>();
        for (int i = 0; i < ticks; i += 2) {
            Vec3d next = target.center(i);
            if (!visible.test(next)) return List.of();
            path.add(next);
        }
        Vec3d impact = target.centerAt(ticks);
        if (!visible.test(impact)) return List.of();
        path.add(impact);
        return List.copyOf(path);
    }
}
