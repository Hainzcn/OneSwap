package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

/** 空气模型不适用于液体、未加载区块和已被其他碰撞箱截断的线段。 */
final class ProjectilePath {
    private ProjectilePath() {
    }

    static boolean clear(MinecraftClient mc, Vec3d from, Vec3d to, Entity ignored) {
        BlockPos block = BlockPos.ofFloored(to);
        if (!mc.world.isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)
                || !mc.world.getWorldBorder().contains(block)) {
            return false;
        }
        RaycastContext ray = new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.ANY, mc.player);
        if (mc.world.raycast(ray).getType() != HitResult.Type.MISS) {
            return false;
        }
        return mc.world.getOtherEntities(mc.player, new Box(from, to).expand(0.3),
                entity -> entity != ignored && entity.canBeHitByProjectile()
                        && entity.getBoundingBox().expand(0.15).raycast(from, to).isPresent()).isEmpty();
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
