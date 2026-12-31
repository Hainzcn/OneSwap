package com.oneswap.core;

import com.oneswap.core.ProjectileForecast.Kind;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.AbstractSkeletonEntity;
import net.minecraft.entity.mob.BlazeEntity;
import net.minecraft.entity.mob.BreezeEntity;
import net.minecraft.entity.mob.DrownedEntity;
import net.minecraft.entity.mob.GhastEntity;
import net.minecraft.entity.mob.IllusionerEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.PiglinActivity;
import net.minecraft.entity.mob.PiglinEntity;
import net.minecraft.entity.mob.PillagerEntity;
import net.minecraft.entity.mob.WitchEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.util.math.Vec3d;

import java.util.List;

/** 只从同步动作推断准备状态。普通生物的攻击目标不随实体跟踪数据同步，朝向仅用于匹配候选。 */
final class MobShot {
    record Focus(Vec3d feet, Vec3d eye, double height, Vec3d movement, boolean riding) {}
    record Flight(Vec3d origin, Vec3d velocity) {}

    private MobShot() {}

    static boolean nextShot(Kind kind, int elapsed) {
        return switch (kind) {
            // 女巫没有同步抬手动作，ProjectileAttackGoal 的两次投掷间隔为 60 刻。
            case POTION -> elapsed >= 45 && elapsed <= 62;
            case TRIDENT -> elapsed >= 25;
            case BREEZE -> elapsed > 4;
            case SMALL_FIREBALL -> elapsed >= 3;
            default -> elapsed > 2;
        };
    }

    static Kind preparing(MobEntity mob, int tick) {
        Kind kind = action(mob);
        return kind != null && ShotHistory.INSTANCE.ready(ShotHistory.Key.of(mob, kind), tick) ? kind : null;
    }

    private static Kind action(MobEntity mob) {
        if (mob instanceof AbstractSkeletonEntity || mob instanceof IllusionerEntity) {
            return mob.isAttacking() && mob.isUsingItem() && mob.getActiveItem().isOf(Items.BOW) ? Kind.ARROW : null;
        }
        if (mob instanceof PillagerEntity pillager) {
            return crossbow(mob, pillager.isCharging()) ? Kind.ARROW : null;
        }
        if (mob instanceof PiglinEntity piglin) {
            return crossbow(mob, piglin.getActivity() == PiglinActivity.CROSSBOW_CHARGE) ? Kind.ARROW : null;
        }
        if (mob instanceof DrownedEntity) {
            return mob.isAttacking() && mob.isUsingItem() && mob.getActiveItem().isOf(Items.TRIDENT) ? Kind.TRIDENT : null;
        }
        if (mob instanceof BlazeEntity blaze && blaze.isOnFire()) return Kind.SMALL_FIREBALL;
        if (mob instanceof GhastEntity ghast && ghast.isShooting()) return Kind.FIREBALL;
        if (mob instanceof BreezeEntity && mob.getPose() == EntityPose.SHOOTING) return Kind.BREEZE;
        if (mob instanceof WitchEntity witch && !witch.isDrinking()) return Kind.POTION;
        return null;
    }

    private static boolean crossbow(MobEntity mob, boolean charging) {
        return (charging && mob.isHolding(Items.CROSSBOW))
                || RangedShot.loadedArrow(mob.getMainHandStack()) || RangedShot.loadedArrow(mob.getOffHandStack());
    }

    static Flight predict(MobEntity shooter, Kind kind, List<LivingEntity> candidates) {
        Vec3d look = kind == Kind.FIREBALL ? shooter.getRotationVector() : ThreatAwareness.look(shooter);
        var eye = shooter.getEyePos();
        LivingEntity target = null;
        double best = Double.POSITIVE_INFINITY;
        for (var entity : candidates) {
            if (entity == shooter || shooter.isTeammate(entity) || entity.isConnectedThroughVehicle(shooter)
                    || entity instanceof PlayerEntity player && player.isCreative()) continue;
            var to = (kind == Kind.BREEZE ? entity.getEntityPos() : entity.getEyePos()).subtract(eye);
            double score = score(kind, look, to);
            if (score < best) {
                best = score;
                target = entity;
            }
        }
        if (target == null) return null;
        var focus = new Focus(target.getEntityPos(), target.getEyePos(), target.getHeight(),
                Targeting.movement(target), target.hasVehicle());
        return flight(kind, shooter.getEntityPos(), eye, shooter.getHeight(), look, focus);
    }

    static double score(Kind kind, Vec3d look, Vec3d to) {
        double range = switch (kind) {
            case FIREBALL -> 64;
            case SMALL_FIREBALL -> 48;
            case BREEZE -> 24;
            case POTION -> 10;
            default -> 20;
        };
        if (to.lengthSquared() > range * range) return Double.POSITIVE_INFINITY;
        // 恶魂只跟随目标的水平转角，没有同步目标仰角。
        Vec3d axis = kind == Kind.FIREBALL ? new Vec3d(look.x, 0, look.z).normalize() : look;
        Vec3d delta = kind == Kind.FIREBALL ? new Vec3d(to.x, 0, to.z) : to;
        double cos = axis.dotProduct(delta.normalize());
        if (cos < Math.cos(Math.toRadians(kind == Kind.FIREBALL ? 3 : 6))) return Double.POSITIVE_INFINITY;
        return (1 - cos) * 2000 + to.lengthSquared() / (range * range);
    }

    /** 复现原版各类 shootAt 的无散度中心线。生物射击使用目标位置，不继承射手的移动速度。 */
    static Flight flight(Kind kind, Vec3d feet, Vec3d eye, double height, Vec3d look, Focus target) {
        Vec3d origin = eye.add(0, -0.1F, 0);
        Vec3d mid = feet.add(0, height * 0.5, 0);
        Vec3d center = target.feet.add(0, target.height * 0.5, 0);
        return switch (kind) {
            case ARROW, TRIDENT -> {
                var to = target.feet.add(0, target.height / 3, 0).subtract(origin);
                yield new Flight(origin, to.add(0, to.horizontalLength() * 0.2F, 0).normalize().multiply(1.6F));
            }
            case SMALL_FIREBALL -> new Flight(mid.add(0, 0.5, 0), center.subtract(mid).normalize().multiply(0.1));
            case FIREBALL -> {
                var muzzle = mid.add(look.x * 4, 0.5, look.z * 4);
                yield new Flight(muzzle, center.subtract(muzzle).normalize().multiply(0.1));
            }
            case BREEZE -> {
                var muzzle = mid.add(0, 0.3F, 0);
                var to = target.feet.add(0, target.height * (target.riding ? 0.8 : 0.3), 0).subtract(muzzle);
                yield new Flight(muzzle, to.normalize().multiply(0.7F));
            }
            case POTION -> {
                var to = target.eye.add(target.movement.x, -1.1F, target.movement.z).subtract(feet);
                yield new Flight(origin, to.add(0, to.horizontalLength() * 0.2, 0).normalize().multiply(0.75F));
            }
            default -> throw new IllegalArgumentException(kind.name());
        };
    }
}
