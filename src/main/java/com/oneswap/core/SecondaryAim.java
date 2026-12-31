package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

/** 候选评分只求无障碍中心解。进入显示预算后才按发射方向检查通路，绝不复用旧可见性。 */
final class SecondaryAim {
    record Solution(Vec3d point, Vec3d direction, double ticks) {
        boolean clear(ArrowBallistics arrow, BiPredicate<Vec3d, Vec3d> clear) {
            return arrow.clear(new ArrowBallistics.Solution(direction, ticks), clear);
        }
    }

    record Estimate(RangedShot shot, Vec3d velocity, Solution solution, int tick) {
        Solution reuse(int now, int slot, Vec3d center, Vec3d v, RangedShot current) {
            if (tick != now - 1 || (now + slot) % 2 == 0 || shot.weapon() != current.weapon()) return null;
            double t = solution.ticks;
            Vec3d point = center.add(v.multiply(t));
            if (point.squaredDistanceTo(solution.point) >= 1) return null;
            // 固定飞行时间后，重力位移相消。若新目标已离开可达球面，重新求相遇时刻。
            double scale = ArrowBallistics.reach(t, 1);
            var old = shot.projectile();
            var next = current.projectile();
            Vec3d relative = solution.direction.multiply(old.speed() * scale)
                    .add(point.subtract(solution.point)).subtract(next.origin().subtract(old.origin()))
                    .subtract(next.carry().subtract(old.carry()).multiply(scale));
            if (Math.abs(relative.length() - next.speed() * scale) > 0.025) return null;
            return new Solution(point, relative.normalize(), t);
        }
    }

    private final Map<UUID, Estimate> active = new HashMap<>();

    void clear() { active.clear(); }

    Map<UUID, Solution> solve(MinecraftClient mc, RangedShot shot, List<TargetScan.Candidate> targets) {
        var next = new HashMap<UUID, Solution>();
        int now = mc.player.age;
        var arrow = shot.projectile();
        if (arrow.speed() > 0) {
            for (int i = 0; i < targets.size(); i++) {
                var a = targets.get(i);
                var entity = a.entity();
                var motion = TargetTrack.motion(mc, entity);
                Vec3d center = motion.position().add(0, entity.getBoundingBox().getLengthY() / 2, 0);
                Vec3d v = motion.velocity();
                var old = active.get(a.id());
                if (!entity.isOnGround()) {
                    var path = TargetTrack.get(mc, entity);
                    var hit = arrow.solve(path::center);
                    if (hit != null) next.put(a.id(), new Solution(path.centerAt(hit.ticks()), hit.direction(), hit.ticks()));
                    active.remove(a.id());
                    continue;
                }
                Solution result = old == null || motion.snap() || old.velocity.squaredDistanceTo(v) > 0.04 ? null : old.reuse(now, i, center, v, shot);
                if (result == null) {
                    result = predict(arrow, center, v);
                    if (result == null) continue;
                    active.put(a.id(), new Estimate(shot, v, result, now));
                }
                next.put(a.id(), result);
            }
        }
        active.keySet().retainAll(next.keySet());
        return Map.copyOf(next);
    }

    static Solution predict(ArrowBallistics arrow, Vec3d center, Vec3d velocity) {
        var hit = arrow.solve(t -> center.add(velocity.multiply(t)));
        if (hit == null || hit.ticks() > 45) return null;
        return new Solution(center.add(velocity.multiply(hit.ticks())), hit.direction(), hit.ticks());
    }
}
