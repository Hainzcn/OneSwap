package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

/** 次目标只缓存短期提前量。复用时仍检查当刻视线、运动和武器状态。 */
final class SecondaryAim {
    record Estimate(Vec3d center, Vec3d lead, Vec3d velocity, int tick, double speed, RangedShot.Weapon weapon) {
        boolean reusable(int now, int slot, Vec3d current, RangedShot shot) {
            return tick == now - 1 && (now + slot) % 2 != 0 && weapon == shot.weapon()
                    && center.squaredDistanceTo(current) < 1 && Math.abs(speed - shot.projectile().speed()) < 0.25;
        }
    }
    private final Map<UUID, Estimate> active = new HashMap<>();

    boolean tracking(UUID id) { return active.containsKey(id); }
    void clear() { active.clear(); }

    Map<UUID, Vec3d> update(MinecraftClient mc, RangedShot shot, List<TargetScan.Candidate> targets) {
        if (targets.isEmpty()) {
            clear();
            return Map.of();
        }
        int now = mc.player.age;
        var arrow = shot.projectile();
        var next = new HashMap<UUID, Vec3d>();
        for (int i = 0; i < targets.size(); i++) {
            var target = targets.get(i);
            var entity = target.entity();
            Vec3d center = entity.getBoundingBox().getCenter();
            Vec3d v = Targeting.movement(entity);
            var old = active.get(target.id());
            if (!entity.isOnGround() || Math.abs(v.y) > 0.05 || v.lengthSquared() > 1
                    || old != null && old.velocity.squaredDistanceTo(v) > 0.04) continue;
            Vec3d point;
            if (old != null && old.reusable(now, i, center, shot)) {
                point = center.add(old.lead.multiply(old.speed / arrow.speed()));
            } else {
                point = predict(arrow, center, v, ProjectilePath.ranged(mc, entity));
                if (point == null) continue;
                active.put(target.id(), new Estimate(center, point.subtract(center), v, now, arrow.speed(), shot.weapon()));
            }
            if (Targeting.open(mc, mc.player.getEyePos(), point)) next.put(target.id(), point);
        }
        active.keySet().retainAll(next.keySet());
        return next;
    }

    static Vec3d predict(ArrowBallistics arrow, Vec3d center, Vec3d velocity, BiPredicate<Vec3d, Vec3d> clear) {
        var hit = arrow.solve(t -> center.add(velocity.multiply(t)));
        if (hit == null || hit.ticks() > 30 || !arrow.clear(hit, clear)) return null;
        return center.add(velocity.multiply(hit.ticks()));
    }
}
