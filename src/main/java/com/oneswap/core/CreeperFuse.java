package com.oneswap.core;

import com.oneswap.core.ThreatAwareness.Charge;
import com.oneswap.mixin.CreeperAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.util.math.Vec3d;

import java.util.Collection;
import java.util.UUID;

/** 引信只表明准备状态。原版爆炸包只携带爆心与威力，不包含引爆者身份。 */
record CreeperFuse(UUID uuid, int id, Vec3d feet, int power, Charge charge) {
    private static final double TOLERANCE = 1;

    static CreeperFuse observe(MinecraftClient mc, CreeperEntity creeper) {
        if (!priming(creeper.getFuseSpeed(), creeper.isIgnited())) return null;
        if (!TargetScan.eligible(mc, creeper) || mc.player.isTeammate(creeper)) return null;
        var data = (CreeperAccessor) creeper;
        return sample(creeper.getUuid(), creeper.getId(), creeper.getEntityPos(), mc.player.getEntityPos(),
                data.oneswap$explosionRadius(), creeper.isCharged(), data.oneswap$currentFuseTime(), data.oneswap$fuseTime());
    }

    static boolean priming(int speed, boolean ignited) {
        return speed > 0 || ignited;
    }

    static boolean inRange(Vec3d origin, Vec3d observer, double power) {
        return power > 0 && origin.squaredDistanceTo(observer) <= 4 * power * power;
    }

    static CreeperFuse sample(UUID uuid, int id, Vec3d feet, Vec3d observer, int radius, boolean charged,
                              int elapsed, int duration) {
        int power = charged ? 2 * radius : radius;
        if (!inRange(feet, observer, power)) return null;
        // getLerpedFuseTime 的分母是 fuseTime - 2，原版闪烁会比引信提前两刻满格。
        var charge = duration > 0 ? Charge.at(0, elapsed / (float) duration) : Charge.UNKNOWN;
        return new CreeperFuse(uuid, id, feet, power, charge);
    }

    static CreeperFuse match(Collection<CreeperFuse> active, Vec3d center, float power, Vec3d observer) {
        if (!inRange(center, observer, power)) return null;
        CreeperFuse found = null;
        for (var fuse : active) {
            if (fuse.power != power || fuse.feet.squaredDistanceTo(center) > TOLERANCE * TOLERANCE) continue;
            if (found != null) return null;
            found = fuse;
        }
        return found;
    }
}
