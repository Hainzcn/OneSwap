package com.oneswap.core;

import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.RangedShot.Held;
import com.oneswap.core.RangedShot.Weapon;
import com.oneswap.core.ThreatAwareness.Charge;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.EntityPose;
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
import net.minecraft.item.CrossbowItem;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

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

    record Action(Kind kind, Held held, int duration, boolean loaded) {
        Charge charge(int tick, int since, int shots, int lastShot) {
            int elapsed = tick - since;
            if (shots > 0 && tick <= lastShot) return null;
            return switch (kind) {
                case ARROW -> Charge.at(since, loaded ? 1 : Math.max(elapsed, held.ticks()) / (float) duration);
                case SMALL_FIREBALL -> shots == 0 ? Charge.at(since, elapsed / (float) duration)
                        : shots < 3 ? Charge.interval(lastShot, (tick - lastShot) / 6f) : null;
                // 张口只同步第 11 至 19 刻。第 20 刻出手时同步撤销张口。
                case FIREBALL -> Charge.at(since, (11 + Math.min(elapsed, 8)) / (float) duration);
                case BREEZE -> Charge.at(since, elapsed / (float) duration);
                // 举戟贯穿整段攻击，不能用物品使用时间推断首次投掷。
                case TRIDENT -> shots > 0 && tick - lastShot <= duration
                        ? Charge.interval(lastShot, (tick - lastShot) / (float) duration) : Charge.UNKNOWN;
                case POTION -> Charge.UNKNOWN;
                default -> throw new IllegalArgumentException(kind.name());
            };
        }
    }

    static Kind aimedAt(MinecraftClient mc, MobEntity mob, boolean sense) {
        var action = action(mob);
        var self = mc.player;
        if (action == null || self.isCreative() || mob.isConnectedThroughVehicle(self)) return null;
        var kind = action.kind;
        double dx = self.getX() - mob.getX(), dz = self.getZ() - mob.getZ();
        double dy = (kind == Kind.BREEZE ? self.getY() : self.getEyeY()) - mob.getEyeY();
        if (!inRange(kind, mob.getPitch(), dx, dy, dz)) return null;
        var key = ShotHistory.Key.of(mob, kind);
        float yaw = kind == Kind.FIREBALL ? mob.getYaw() : mob.getHeadYaw();
        var charge = ShotHistory.INSTANCE.observeMob(key, action, self.age, yaw, dx, dz);
        if (charge == null) return null;
        if (sense) ThreatAwareness.aim(mc, mob, charge);
        return ShotHistory.INSTANCE.ready(key, self.age) ? kind : null;
    }

    static Action action(MobEntity mob) {
        if (mob instanceof AbstractSkeletonEntity || mob instanceof IllusionerEntity) {
            return using(mob, Weapon.BOW);
        }
        if (mob instanceof PillagerEntity pillager) return crossbow(mob, pillager.isCharging());
        if (mob instanceof PiglinEntity piglin) return crossbow(mob, piglin.getActivity() == PiglinActivity.CROSSBOW_CHARGE);
        if (mob instanceof DrownedEntity) return using(mob, Weapon.TRIDENT);
        if (mob instanceof BlazeEntity blaze && blaze.isOnFire()) return new Action(Kind.SMALL_FIREBALL, null, 60, false);
        if (mob instanceof GhastEntity ghast && ghast.isShooting()) return new Action(Kind.FIREBALL, null, 20, false);
        if (mob instanceof BreezeEntity && mob.getPose() == EntityPose.SHOOTING) return new Action(Kind.BREEZE, null, 15, false);
        if (mob instanceof WitchEntity witch && !witch.isDrinking()) return new Action(Kind.POTION, null, 0, false);
        return null;
    }

    private static Action using(MobEntity mob, Weapon weapon) {
        var item = weapon == Weapon.BOW ? Items.BOW : Items.TRIDENT;
        if (!mob.isAttacking() || !mob.isUsingItem() || !mob.getActiveItem().isOf(item)
                || !mob.getStackInHand(mob.getActiveHand()).isOf(item)) return null;
        var held = new Held(weapon, mob.getActiveHand(), mob.getItemUseTime());
        return new Action(IncomingAim.kind(held), held, weapon == Weapon.BOW ? 20 : 40, false);
    }

    private static Action crossbow(MobEntity mob, boolean charging) {
        Hand hand = mob.isUsingItem() ? mob.getActiveHand()
                : mob.getMainHandStack().isOf(Items.CROSSBOW) ? Hand.MAIN_HAND : Hand.OFF_HAND;
        var stack = mob.getStackInHand(hand);
        if (!stack.isOf(Items.CROSSBOW)) return null;
        boolean loaded = RangedShot.loadedArrow(stack);
        if (!loaded && !charging) return null;
        int ticks = mob.isUsingItem() ? mob.getItemUseTime() : 0;
        return new Action(Kind.ARROW, new Held(Weapon.CROSSBOW, hand, ticks),
                Math.max(1, CrossbowItem.getPullTime(stack, mob)), loaded);
    }

    static boolean inRange(Kind kind, float pitch, double dx, double dy, double dz) {
        double range = switch (kind) {
            case FIREBALL -> 64;
            case SMALL_FIREBALL -> 48;
            case BREEZE -> 24;
            case POTION -> 10;
            default -> 20;
        };
        double horizontal = dx * dx + dz * dz;
        if (horizontal + dy * dy > range * range) return false;
        // 恶魂只同步目标的水平转角，其余生物还需对准本人的高度。
        if (kind == Kind.FIREBALL) return true;
        double elevation = Math.toDegrees(Math.atan2(dy, Math.sqrt(horizontal)));
        return Math.abs(MathHelper.wrapDegrees(pitch + elevation)) <= 6;
    }

    static Flight predict(MobEntity shooter, Kind kind, PlayerEntity self) {
        var focus = new Focus(self.getEntityPos(), self.getEyePos(), self.getHeight(),
                Targeting.movement(self), self.hasVehicle());
        return flight(kind, shooter.getEntityPos(), shooter.getEyePos(), shooter.getHeight(),
                shooter.getRotationVector(), focus);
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
