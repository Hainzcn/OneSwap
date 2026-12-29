package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

/** 在本地可见玩家中按准星夹角选择，排除旁观者、队友与被遮挡的目标。 */
final class Targeting {
    private Targeting() {
    }

    static PlayerEntity acquire(MinecraftClient mc, double range, double angle) {
        Vec3d eye = mc.player.getEyePos();
        Vec3d look = mc.player.getRotationVector();
        double best = Math.cos(Math.toRadians(angle));
        PlayerEntity result = null;
        for (PlayerEntity target : mc.world.getPlayers()) {
            Vec3d delta = target.getBoundingBox().getCenter().subtract(eye);
            double score = look.dotProduct(delta.normalize());
            if (score > best && visible(mc, target, range)) {
                best = score;
                result = target;
            }
        }
        return result;
    }

    static boolean visible(MinecraftClient mc, PlayerEntity target, double range) {
        return target != null && target != mc.player && target.getEntityWorld() == mc.world
                && target.isAlive() && !target.isRemoved() && !target.isSpectator()
                && !mc.player.isTeammate(target) && !target.isInvisibleTo(mc.player)
                && mc.player.squaredDistanceTo(target) <= range * range && mc.player.canSee(target);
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
