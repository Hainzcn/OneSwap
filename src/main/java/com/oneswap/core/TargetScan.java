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
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;

/** 候选只活到本刻结束。穿墙权限不参与射线、焦点与交互目标判定。 */
final class TargetScan {
    static final int RANGE = 96;

    enum Kind { FRIEND, NEUTRAL, MONSTER }
    record Candidate(UUID id, LivingEntity entity, Kind kind, boolean enemy, boolean manual, boolean red,
                     double distance, double angle, boolean visible, boolean hovered, boolean actual, Vec3d meleeMotion) {
        boolean automatic() { return enemy && (red || kind == Kind.MONSTER); }
    }

    private record Entry(LivingEntity entity, Kind kind, boolean enemy, boolean manual, boolean red,
                         double distance, boolean priority, Vec3d meleeMotion) {
        static final Comparator<Entry> ORDER = Comparator.comparingInt(Entry::tier)
                .thenComparingDouble(Entry::distance).thenComparingInt(a -> a.entity.getId());

        int tier() {
            if (priority || red) return 0;
            if (distance <= 32) return 1;
            return kind == Kind.MONSTER || entity instanceof PlayerEntity ? 2 : 3;
        }
    }

    static boolean eligible(MinecraftClient mc, Entity e) {
        return e instanceof LivingEntity && e != mc.player && !(e instanceof ArmorStandEntity)
                && e.getEntityWorld() == mc.world && e.isAlive() && !e.isRemoved() && !e.isSpectator()
                && !e.isInvisibleTo(mc.player) && e.squaredDistanceTo(mc.player) <= RANGE * RANGE;
    }

    static int simulationDistance(boolean local, int client, int server) {
        return Math.max(0, local || server < 0 ? client : server);
    }

    private static int simulationDistance(MinecraftClient mc) {
        return simulationDistance(mc.isInSingleplayer(), mc.options.getSimulationDistance().getValue(),
                mc.world.getSimulationDistance());
    }

    static Box searchBounds(Vec3d player, ChunkPos center, int chunks) {
        int pad = Math.min(chunks, RANGE / 16) * 16;
        return new Box(Math.max(player.x - RANGE, center.getStartX() - pad), player.y - RANGE,
                Math.max(player.z - RANGE, center.getStartZ() - pad),
                Math.min(player.x + RANGE, center.getEndX() + 1 + pad), player.y + RANGE,
                Math.min(player.z + RANGE, center.getEndZ() + 1 + pad));
    }

    static boolean renderable(MinecraftClient mc, Entity e) {
        return eligible(mc, e) && inViewDistance(mc, e, simulationDistance(mc));
    }

    private static boolean inViewDistance(MinecraftClient mc, Entity e, int chunks) {
        var chunk = e.getChunkPos();
        if (chunk.getChebyshevDistance(mc.player.getChunkPos()) > chunks) return false;
        var camera = mc.gameRenderer.getCamera().getCameraPos();
        // 1.21.11 的 ClientWorld.isChunkLoaded 恒为真，区块管理器才检查实际缓存。
        return e.shouldRender(camera.x, camera.y, camera.z)
                && mc.world.getChunkManager().isChunkLoaded(chunk.x, chunk.z)
                && (mc.world.isOutOfHeightLimit(e.getBlockY()) || mc.worldRenderer.isRenderingReady(e.getBlockPos()));
    }

    static boolean red(LivingEntity entity, boolean manual, OneSwapConfig cfg) {
        return entity instanceof PlayerEntity ? manual || cfg.hostilePlayerTracking
                && DamageLedger.INSTANCE.hostile(entity.getUuid()) : DamageLedger.INSTANCE.attackedBy(entity.getUuid());
    }

    static Kind classify(LivingEntity e) {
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
                                   UUID focus, Set<UUID> locks, int ordinaryLimit, boolean measureAngle,
                                   boolean freeSmash, MaceWindow descent) {
        var self = mc.player;
        var eye = self.getEyePos();
        var look = self.getRotationVector();
        var end = eye.add(look.multiply(RANGE));
        Entity actual = mc.crosshairTarget instanceof EntityHitResult hit ? hit.getEntity() : null;
        var entries = new ArrayList<Entry>();
        int probeLimit = ordinaryLimit * 2;
        var nearestOrdinary = new PriorityQueue<>(probeLimit, Entry.ORDER.reversed());
        Entity hovered = null;
        double nearest = Double.POSITIVE_INFINITY;
        var view = HudView.capture(mc.gameRenderer);
        int chunks = simulationDistance(mc);
        boolean tracking = descent.tracking();
        var bounds = searchBounds(self.getEntityPos(), self.getChunkPos(), chunks);
        for (var e : mc.world.getEntitiesByClass(LivingEntity.class, bounds, entity -> eligible(mc, entity))) {
            Box box = e.getBoundingBox();
            boolean held = e.getUuid().equals(focus) || locks.contains(e.getUuid());
            boolean ordinaryView = held || e == actual || view.intersects(box, cfg.markerView);
            boolean near = !ordinaryView && freeSmash && self.canInteractWithEntity(e, 0);
            if (!ordinaryView && !near && (!tracking || !view.intersects(box, 100))) continue;
            if (!inViewDistance(mc, e, chunks)) continue;
            var relation = MarkerPolicy.relation(mc, e, cfg);
            String type = net.minecraft.registry.Registries.ENTITY_TYPE.getId(e.getType()).toString();
            if (!relation.shown(cfg, type, locks.contains(e.getUuid()))) continue;
            boolean enemy = !relation.teammate();
            boolean manual = relation.manual();
            boolean red = relation.red();
            Vec3d meleeMotion = tracking ? descent.candidateMotion(e) : null;
            if (!ordinaryView && !(near && red) && meleeMotion == null) continue;
            boolean recent = AttackMemory.INSTANCE.strength(e.getUuid(), self.age) > 0;
            Vec3d point = box.contains(eye) ? eye : box.raycast(eye, end).orElse(null);
            if (point != null && point.squaredDistanceTo(eye) < nearest && e.canHit()) {
                nearest = point.squaredDistanceTo(eye);
                hovered = e;
            }
            double distance = self.distanceTo(e);
            boolean priority = meleeMotion != null || held || recent || e == actual || point != null;
            if (!priority && !red && distance > 32 && previous != null && (e.getId() + self.age) % 4 != 0) {
                var prior = previous.byId().get(e.getId());
                if (prior == null || !prior.uuid().equals(e.getUuid())) continue;
            }
            var entry = new Entry(e, enemy ? classify(e) : Kind.FRIEND, enemy, manual, red, distance, priority, meleeMotion);
            if (priority || red) {
                entries.add(entry);
            } else if (nearestOrdinary.size() < probeLimit) {
                nearestOrdinary.add(entry);
            } else if (Entry.ORDER.compare(entry, nearestOrdinary.peek()) < 0) {
                nearestOrdinary.poll();
                nearestOrdinary.add(entry);
            }
        }
        if (hovered != null && !Targeting.open(mc, eye, eye.add(look.multiply(Math.sqrt(nearest))))) {
            hovered = null;
        }
        entries.addAll(nearestOrdinary);
        entries.sort(Entry.ORDER);
        var result = new ArrayList<Candidate>();
        int ordinary = 0;
        int probes = 0;
        for (Entry a : entries) {
            var e = a.entity;
            boolean priority = a.meleeMotion != null || a.red || e == actual || e == hovered
                    || e.getUuid().equals(focus) || locks.contains(e.getUuid());
            if (!priority && (ordinary >= ordinaryLimit || ++probes > probeLimit)) continue;
            var box = e.getBoundingBox();
            boolean visible = e == hovered || Targeting.open(mc, eye, box.getCenter());
            if (!visible && !(a.red && cfg.showHiddenEnemies())) continue;
            if (!priority) ordinary++;
            double angle = !measureAngle || !visible || !a.enemy ? 180 : e == hovered ? 0 : Targeting.angle(eye, look, box);
            result.add(new Candidate(e.getUuid(), e, a.kind, a.enemy, a.manual, a.red, a.distance,
                    angle, visible, hovered == e, actual == e, a.meleeMotion));
        }
        return result;
    }
}
