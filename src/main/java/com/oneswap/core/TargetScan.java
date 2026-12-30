package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.mob.Angerable;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** 候选只活到本刻结束。穿墙权限不参与射线、焦点与交互目标判定。 */
final class TargetScan {
    enum Kind { FRIEND, NEUTRAL, MONSTER }
    record Candidate(UUID id, LivingEntity entity, Kind kind, boolean enemy, boolean manual, boolean red,
                     double distance, double angle, boolean visible, boolean hovered, boolean actual) {
        boolean automatic() { return enemy && (red || kind == Kind.MONSTER); }
    }

    private record Entry(LivingEntity entity, Kind kind, boolean enemy, boolean manual, boolean red,
                         double distance, boolean priority) {
        int tier() {
            if (priority || red) return 0;
            if (distance <= 32) return 1;
            return kind == Kind.MONSTER || entity instanceof PlayerEntity ? 2 : 3;
        }
    }

    static boolean eligible(MinecraftClient mc, Entity e) {
        return e instanceof LivingEntity && e != mc.player && !(e instanceof ArmorStandEntity)
                && e.getEntityWorld() == mc.world && e.isAlive() && !e.isRemoved() && !e.isSpectator()
                && !e.isInvisibleTo(mc.player) && e.squaredDistanceTo(mc.player) <= 96 * 96;
    }

    private static Kind classify(LivingEntity e) {
        if (e instanceof PlayerEntity) return Kind.FRIEND;
        var type = e.getType();
        if (e instanceof Angerable || type == EntityType.SPIDER || type == EntityType.CAVE_SPIDER
                || type == EntityType.PIGLIN || type == EntityType.PANDA || type == EntityType.LLAMA
                || type == EntityType.TRADER_LLAMA || type == EntityType.DOLPHIN || type == EntityType.GOAT) {
            return Kind.NEUTRAL;
        }
        return e instanceof Monster ? Kind.MONSTER : Kind.FRIEND;
    }

    static List<Candidate> collect(MinecraftClient mc, OneSwapConfig cfg, CombatScene previous,
                                   UUID focus, int ordinaryLimit) {
        var self = mc.player;
        var eye = self.getEyePos();
        var look = self.getRotationVector();
        var end = eye.add(look.multiply(96));
        Entity actual = mc.crosshairTarget instanceof EntityHitResult hit ? hit.getEntity() : null;
        var entries = new ArrayList<Entry>();
        Entity hovered = null;
        double nearest = Double.POSITIVE_INFINITY;
        var camera = mc.gameRenderer.getCamera();
        var orientation = camera.getRotation().conjugate(new org.joml.Quaternionf());
        double vertical = Math.tan(Math.toRadians(Math.min(85, mc.options.getFov().getValue() * 0.65)));
        double horizontal = vertical * mc.getWindow().getScaledWidth() / Math.max(1, mc.getWindow().getScaledHeight());
        for (Entity raw : mc.world.getEntities()) {
            if (!eligible(mc, raw)) continue;
            LivingEntity e = (LivingEntity) raw;
            Box box = e.getBoundingBox();
            var local = box.getCenter().subtract(camera.getCameraPos()).toVector3f().rotate(orientation);
            double margin = 1 + box.getLengthX() + box.getLengthY();
            boolean held = e.getUuid().equals(focus);
            boolean recent = AttackMemory.INSTANCE.strength(e.getUuid(), self.age) > 0;
            if (!held && e != actual && (local.z > margin || Math.abs(local.x) > margin - local.z * horizontal
                    || Math.abs(local.y) > margin - local.z * vertical)) continue;
            Vec3d point = box.contains(eye) ? eye : box.raycast(eye, end).orElse(null);
            if (point != null && point.squaredDistanceTo(eye) < nearest && e.canHit()) {
                nearest = point.squaredDistanceTo(eye);
                hovered = e;
            }
            boolean enemy = !self.isTeammate(e);
            boolean manual = enemy && e instanceof PlayerEntity p && EnemyMarks.preferred(p);
            boolean red = enemy && (e instanceof PlayerEntity ? manual || cfg.hostilePlayerTracking
                    && DamageLedger.INSTANCE.hostile(e.getUuid()) : DamageLedger.INSTANCE.attackedBy(e.getUuid()));
            double distance = self.distanceTo(e);
            boolean priority = held || recent || e == actual || point != null;
            if (!priority && !red && distance > 32 && previous != null && (e.getId() + self.age) % 4 != 0) {
                var prior = previous.byId().get(e.getId());
                if (prior == null || !prior.uuid().equals(e.getUuid())) continue;
            }
            entries.add(new Entry(e, enemy ? classify(e) : Kind.FRIEND, enemy, manual, red, distance, priority));
        }
        if (hovered != null && !Targeting.open(mc, eye, eye.add(look.multiply(Math.sqrt(nearest))))) {
            hovered = null;
        }
        entries.sort(Comparator.comparingInt(Entry::tier).thenComparingDouble(Entry::distance)
                .thenComparingInt(a -> a.entity.getId()));
        var result = new ArrayList<Candidate>();
        int ordinary = 0;
        int probes = 0;
        for (Entry a : entries) {
            var e = a.entity;
            boolean priority = a.red || e == actual || e == hovered || e.getUuid().equals(focus);
            if (!priority && (ordinary >= ordinaryLimit || ++probes > ordinaryLimit * 2)) continue;
            var box = e.getBoundingBox();
            boolean visible = e == hovered || Targeting.open(mc, eye, box.getCenter());
            if (!visible && !(a.red && cfg.showHiddenEnemies())) continue;
            if (!priority) ordinary++;
            result.add(new Candidate(e.getUuid(), e, a.kind, a.enemy, a.manual, a.red, a.distance,
                    Targeting.angle(eye, look, box), visible, hovered == e, actual == e));
        }
        return result;
    }
}
