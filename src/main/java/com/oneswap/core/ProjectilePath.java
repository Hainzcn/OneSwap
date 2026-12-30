package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

/** 空气模型不适用于液体、未加载区块和已被其他碰撞箱截断的线段。 */
final class ProjectilePath {
    private ProjectilePath() {
    }

    private static boolean air(MinecraftClient mc, Vec3d from, Vec3d to) {
        BlockPos block = BlockPos.ofFloored(to);
        if (!mc.world.isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)
                || !mc.world.getWorldBorder().contains(block)) {
            return false;
        }
        RaycastContext ray = new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.ANY, mc.player);
        return mc.world.raycast(ray).getType() == HitResult.Type.MISS;
    }

    static boolean clear(MinecraftClient mc, Vec3d from, Vec3d to, Entity ignored) {
        return air(mc, from, to) && obstacles(mc, new Box(from, to).expand(0.3), ignored)
                .stream().noneMatch(entity -> intersects(entity, from, to));
    }

    private static boolean intersects(Entity entity, Vec3d from, Vec3d to) {
        return entity.getBoundingBox().expand(0.15).raycast(from, to).isPresent();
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
            if (!air(mc, from, to)) {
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
