package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Items;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

/** 只观察本次下落。实际发出重锤攻击后停止提示，不能从客户端推断服务端伤害。 */
public final class MaceWindow {
    public enum Cue { WAIT, READY, MISSED, SHIELD, DETACH }

    static final class Timeline {
        private int recent;
        private int missed;
        private boolean attacked;

        Cue update(boolean grounded, boolean descending, Cue visible) {
            if (grounded) {
                if (recent > 0 && !attacked) {
                    missed = 6;
                }
                recent = 0;
                attacked = false;
                if (missed > 0) {
                    missed--;
                    return Cue.MISSED;
                }
                return null;
            }
            missed = 0;
            if (!descending) {
                clear();
                return null;
            }
            if (attacked) {
                return null;
            }
            recent = visible == Cue.READY ? 4 : Math.max(0, recent - 1);
            return visible;
        }

        void strike() {
            attacked = true;
        }

        void clear() {
            recent = 0;
            missed = 0;
            attacked = false;
        }
    }

    private static final Timeline timeline = new Timeline();
    record Result(Cue cue, Map<UUID, Double> windows) {
        static final Result NONE = new Result(null, Map.of());
    }

    private MaceWindow() {}

    public static void recordAttack() {
        timeline.strike();
    }

    static void reset() {
        timeline.clear();
    }

    static Result evaluate(MinecraftClient mc, OneSwapConfig cfg, List<TargetScan.Candidate> candidates) {
        var player = mc.player;
        if (!cfg.maceGuide || player.isTouchingWater() || player.hasVehicle()
                || player.getAbilities().flying || player.isClimbing()) {
            reset();
            return Result.NONE;
        }
        boolean falling = !player.isOnGround() && player.getVelocity().y < -0.05;
        if (!falling || timeline.attacked || !hasWeapon(player, cfg)) {
            return new Result(timeline.update(player.isOnGround(), falling, null), Map.of());
        }
        var targets = candidates.stream()
                .filter(a -> a.visible() && a.enemy() && a.distance() <= 18 && (a.actual() || a.hovered() || a.red()))
                .filter(a -> !player.isGliding() || cfg.elytraSwap && a.entity().getY() < player.getY() - 2)
                .sorted(Comparator.comparingInt((TargetScan.Candidate a) -> a.actual() ? 0 : a.hovered() ? 1 : 2)
                        .thenComparingDouble(TargetScan.Candidate::distance)).toList();
        Cue visible = null;
        if (!targets.isEmpty()) {
            var first = targets.getFirst();
            visible = first.actual() ? observe(player, first.entity(), cfg)
                    : player.isGliding() && first.hovered() ? Cue.DETACH : Cue.WAIT;
        }
        Cue cue = timeline.update(false, true, visible);
        if (cue == null) return Result.NONE;
        List<Vec3d> eyes = fall(player.getEyePos(), player.getVelocity(), player.getFinalGravity(), player.isGliding(),
                (v, offset) -> Entity.adjustMovementForCollisions(player, v, player.getBoundingBox().offset(offset),
                        mc.world, List.of()));
        var windows = new HashMap<UUID, Double>();
        double range = player.getEntityInteractionRange();
        for (int i = 0; i < targets.size(); i++) {
            var a = targets.get(i);
            LivingEntity e = a.entity();
            double ticks = i < 8 ? arrival(eyes, range, e.getBoundingBox(), Targeting.movement(e),
                    (eye, center) -> ProjectilePath.clear(mc, eye, center, e))
                    : Math.clamp(a.distance() - range, 0, 10);
            windows.put(a.id(), ticks);
        }
        return new Result(cue, Map.copyOf(windows));
    }

    static List<Vec3d> fall(Vec3d eye, Vec3d velocity, double gravity, boolean gliding, TargetTrack.Collision collision) {
        var eyes = new ArrayList<Vec3d>();
        eyes.add(eye);
        Vec3d offset = Vec3d.ZERO;
        for (int t = 1; t <= TargetTrack.PREVIEW_TICKS; t++) {
            Vec3d moved = collision.adjust(velocity, offset);
            if (moved.y > velocity.y + 1e-6) break;
            offset = offset.add(moved);
            eyes.add(eye.add(offset));
            if (!gliding) velocity = LandingPhysics.nextVelocity(moved, gravity);
        }
        return eyes;
    }

    static double arrival(List<Vec3d> eyes, double range, Box target, Vec3d velocity,
                          BiPredicate<Vec3d, Vec3d> clear) {
        for (int t = 0; t < eyes.size(); t++) {
            Vec3d eye = eyes.get(t);
            Box box = target.offset(velocity.multiply(t));
            if (box.squaredMagnitude(eye) <= range * range && clear.test(eye, box.getCenter())) return t;
        }
        return Double.POSITIVE_INFINITY;
    }

    private static boolean hasWeapon(ClientPlayerEntity player, OneSwapConfig cfg) {
        WeaponKind source = WeaponScanner.kindOf(player.getMainHandStack());
        if (source == WeaponKind.MACE) {
            return true;
        }
        if (!MeleePlan.allowsMace(source, cfg)) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        int end = cfg.inventoryMaceSwap ? PlayerInventory.MAIN_SIZE : PlayerInventory.HOTBAR_SIZE;
        for (int i = 0; i < end; i++) {
            if (inventory.getStack(i).isOf(Items.MACE)) {
                return true;
            }
        }
        return false;
    }

    private static Cue observe(ClientPlayerEntity player, LivingEntity living, OneSwapConfig cfg) {
        if (player.isGliding()) return Cue.DETACH;
        if (!player.canInteractWithEntity(living, 0) || !MaceEvaluator.canSmash(player, cfg)
                || player.isUsingItem() || SwapController.getInstance().holdsInventory()) return Cue.WAIT;
        if (living.isBlocking()) {
            return Cue.SHIELD;
        }
        if (!player.getMainHandStack().isOf(Items.MACE)) {
            MeleePlan plan = MeleePlan.choose(player, living, cfg);
            if (plan == null || plan.action() != MeleePlan.Action.MACE) {
                return Cue.WAIT;
            }
        }
        return Cue.READY;
    }
}
