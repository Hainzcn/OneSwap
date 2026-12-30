package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

/** 空气模型不适用于液体、未加载区块和已被其他碰撞箱截断的线段。 */
final class ProjectilePath {
    private ProjectilePath() {
    }

    enum Type { BLOCK, ENTITY, UNKNOWN }
    record Hit(Type type, UUID entity, Vec3d position, double time) {}
    record Trace(Hit hit, List<Vec3d> path) {
        static final Trace EMPTY = new Trace(null, List.of());
    }
    private record Body(UUID id, Box box, Vec3d velocity, TargetTrack.Forecast track) {
        Box at(int tick) {
            if (track != null) return Box.of(track.center(tick), track.width(), track.height(), track.width());
            return box.offset(velocity.multiply(tick));
        }
    }

    private static Hit obstruction(MinecraftClient mc, Vec3d from, Vec3d to, int tick) {
        BlockPos block = BlockPos.ofFloored(to);
        if (!mc.world.isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)
                || !mc.world.getWorldBorder().contains(block)) {
            return new Hit(Type.UNKNOWN, null, from, tick);
        }
        RaycastContext ray = new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.ANY, mc.player);
        var hit = mc.world.raycast(ray);
        if (hit.getType() == HitResult.Type.MISS) return null;
        var type = mc.world.getFluidState(hit.getBlockPos()).isEmpty() ? Type.BLOCK : Type.UNKNOWN;
        return new Hit(type, null, hit.getPos(), tick + fraction(from, to, hit.getPos()));
    }

    private static double fraction(Vec3d from, Vec3d to, Vec3d point) {
        return Math.sqrt(from.squaredDistanceTo(point) / Math.max(1e-15, from.squaredDistanceTo(to)));
    }

    /** 在碰撞箱的运动参考系求入射时间，返回世界坐标。同一时刻方块优先。 */
    static Hit nearer(Hit first, Vec3d from, Vec3d to, int tick, UUID id, Box start, Vec3d movement) {
        Vec3d end = to.subtract(movement);
        Vec3d entry = entry(start, from, end);
        if (entry == null) return first;
        double t = fraction(from, end, entry);
        return first != null && first.time <= tick + t ? first
                : new Hit(Type.ENTITY, id, from.lerp(to, t), tick + t);
    }

    static Trace trace(MinecraftClient mc, ArrowBallistics arrow, boolean draw,
                       Entity main, TargetTrack.Forecast forecast) {
        if (arrow.speed() <= 0) return Trace.EMPTY;
        var bodies = new ArrayList<Body>();
        for (Entity e : mc.world.getEntities()) {
            if (e == mc.player || !e.canBeHitByProjectile() || e.isRemoved() || e.isSpectator()) continue;
            var motion = Targeting.movement(e);
            bodies.add(new Body(e.getUuid(), e.getBoundingBox(), motion, e == main ? forecast : null));
        }
        List<Vec3d> path = draw ? new ArrayList<>() : List.of();
        Vec3d velocity = arrow.carry().add(mc.player.getRotationVector().multiply(arrow.speed()));
        Vec3d from = arrow.origin();
        Hit first = null;
        if (draw) path.add(from);
        for (int tick = 0; tick < ArrowBallistics.MAX_TICKS; tick++) {
            Vec3d to = from.add(velocity);
            first = obstruction(mc, from, to, tick);
            double margin = ArrowBallistics.margin(tick + 1);
            Box segment = new Box(from, to).expand(margin + 1e-6);
            for (Body body : bodies) {
                if (body.track == null && !overlaps(segment, body.box, body.velocity, tick)) continue;
                Box start = body.at(tick);
                Vec3d movement = body.track == null ? body.velocity
                        : body.track.center(tick + 1).subtract(body.track.center(tick));
                first = nearer(first, from, to, tick, body.id, start.expand(margin), movement);
            }
            if (draw) path.add(first == null ? to : first.position);
            if (first != null) break;
            from = to;
            velocity = ArrowBallistics.nextVelocity(velocity);
        }
        return new Trace(first, List.copyOf(path));
    }

    private static boolean overlaps(Box path, Box box, Vec3d v, int t) {
        return path.intersects(box.minX + v.x * t + Math.min(0, v.x), box.minY + v.y * t + Math.min(0, v.y),
                box.minZ + v.z * t + Math.min(0, v.z), box.maxX + v.x * t + Math.max(0, v.x),
                box.maxY + v.y * t + Math.max(0, v.y), box.maxZ + v.z * t + Math.max(0, v.z));
    }

    private static Vec3d entry(Box box, Vec3d from, Vec3d to) {
        return box.contains(from) ? from : box.raycast(from, to).orElse(null);
    }

    static boolean clear(MinecraftClient mc, Vec3d from, Vec3d to, Entity ignored) {
        return obstruction(mc, from, to, 0) == null && obstacles(mc, new Box(from, to).expand(0.3), ignored)
                .stream().noneMatch(entity -> intersects(entity, from, to));
    }

    private static boolean intersects(Entity entity, Vec3d from, Vec3d to) {
        return entry(entity.getBoundingBox().expand(0.15), from, to) != null;
    }

    private static List<Entity> obstacles(MinecraftClient mc, Box bounds, Entity ignored) {
        return mc.world.getOtherEntities(mc.player, bounds, e -> e != ignored && e.canBeHitByProjectile());
    }

    /** 同一次热区求解复用相邻线段的候选实体。缓存只存在于当前求解调用内。 */
    static BiPredicate<Vec3d, Vec3d> ranged(MinecraftClient mc, Entity ignored) {
        Map<BlockPos, List<Entity>> cache = new HashMap<>();
        return (from, to) -> {
            if (from.squaredDistanceTo(to) > 36) {
                return clear(mc, from, to, ignored);
            }
            if (obstruction(mc, from, to, 0) != null) {
                return false;
            }
            BlockPos cell = BlockPos.ofFloored(from.multiply(0.125));
            var nearby = cache.computeIfAbsent(cell, key -> {
                Vec3d center = Vec3d.ofCenter(key).multiply(8);
                return obstacles(mc, Box.of(center, 21, 21, 21), ignored);
            });
            for (Entity entity : nearby) {
                if (intersects(entity, from, to)) {
                    return false;
                }
            }
            return true;
        };
    }

    static boolean pearlClear(MinecraftClient mc, PearlBallistics.Pearl pearl, int ticks, Entity ignored) {
        for (int i = 0; i < ticks; i++) {
            PearlBallistics.Pearl next = pearl.next();
            if (!clear(mc, pearl.position(), next.position(), ignored)) {
                return false;
            }
            pearl = next;
        }
        Vec3d offset = pearl.position().subtract(mc.player.getEntityPos());
        return mc.world.isSpaceEmpty(mc.player, mc.player.getBoundingBox().offset(offset));
    }
}
