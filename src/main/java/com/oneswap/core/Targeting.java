package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileUtil;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

/** 在本地可见玩家中按准星夹角选择，排除旁观者、队友与被遮挡的目标。 */
final class Targeting {
    private Targeting() {
    }

    static PlayerEntity acquire(MinecraftClient mc, double range, double angle) {
        Vec3d eye = mc.player.getEyePos();
        Vec3d look = mc.player.getRotationVector();
        double minimum = Math.cos(Math.toRadians(angle));
        double best = minimum;
        PlayerEntity result = null;
        for (PlayerEntity target : mc.world.getPlayers()) {
            Vec3d delta = target.getBoundingBox().getCenter().subtract(eye);
            double alignment = look.dotProduct(delta.normalize());
            if (alignment < minimum) {
                continue;
            }
            double score = alignment + (EnemyMarks.preferred(target) ? 1 : 0);
            if (score > best && visible(mc, target, range)) {
                best = score;
                result = target;
            }
        }
        return result;
    }

    static Entity lookAt(MinecraftClient mc, int range) {
        var player = mc.player;
        Vec3d eye = player.getEyePos();
        Vec3d ray = player.getRotationVector().multiply(range);
        EntityHitResult hit = ProjectileUtil.raycast(player, eye, eye.add(ray),
                player.getBoundingBox().stretch(ray).expand(1),
                entity -> entity instanceof LivingEntity && entity.isAlive() && !entity.isSpectator(), range * range);
        if (hit == null) {
            return null;
        }
        RaycastContext path = new RaycastContext(eye, hit.getPos(), RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE, player);
        return mc.world.raycast(path).getType() == HitResult.Type.MISS ? hit.getEntity() : null;
    }

    static boolean opponent(PlayerEntity observer, Entity target) {
        return target != observer && target.isAlive() && !target.isRemoved() && !target.isSpectator()
                && !observer.isTeammate(target);
    }

    static boolean visible(MinecraftClient mc, LivingEntity target, double range) {
        return target != null && target.getEntityWorld() == mc.world && opponent(mc.player, target)
                && !target.isInvisibleTo(mc.player) && mc.player.squaredDistanceTo(target) <= range * range
                && mc.player.canSee(target);
    }

    static Vec3d movement(Entity entity) {
        Vec3d delta = entity.getEntityPos().subtract(entity.lastX, entity.lastY, entity.lastZ);
        return delta.lengthSquared() > 16 ? Vec3d.ZERO : delta;
    }

    static Vec3d carry(ClientPlayerEntity player) {
        Vec3d delta = movement(player);
        return player.isOnGround() ? new Vec3d(delta.x, 0, delta.z) : delta;
    }

    static Vec3d lead(PlayerEntity target) {
        Vec3d motion = movement(target);
        return motion.horizontalLengthSquared() <= 1 ? motion : Vec3d.ZERO;
    }
}
