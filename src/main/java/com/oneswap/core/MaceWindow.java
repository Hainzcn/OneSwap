package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Items;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.List;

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
    private static Cue cue;
    private static AimGuide.Snapshot forecast;

    static AimGuide.Snapshot forecast() {
        return forecast;
    }

    private MaceWindow() {
    }

    public static void recordAttack() {
        timeline.strike();
        forecast = null;
        cue = null;
    }

    public static Cue current() {
        return cue;
    }

    public static void reset() {
        timeline.clear();
        forecast = null;
        cue = null;
    }

    public static void tick(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        ClientPlayerEntity player = mc.player;
        if (!cfg.hudActive() || !cfg.maceGuide || player == null || mc.world == null || mc.currentScreen != null
                || !player.isAlive() || player.isSpectator() || player.isTouchingWater() || player.hasVehicle()
                || player.getAbilities().flying || player.isClimbing()) {
            reset();
            return;
        }
        forecast = null;
        boolean falling = !player.isOnGround() && player.getVelocity().y < -0.05;
        Cue visible = falling && hasWeapon(player, cfg) ? observe(mc, player, cfg) : null;
        cue = timeline.update(player.isOnGround(), falling, visible);
        if (cue == null) {
            forecast = null;
        }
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

    private static AimGuide.Snapshot project(MinecraftClient mc, LivingEntity target) {
        var player = mc.player;
        var track = TargetTrack.get(mc, target);
        double range = player.getEntityInteractionRange();
        Box self = player.getBoundingBox();
        Vec3d velocity = player.getVelocity();
        Vec3d eye = player.getEyePos();
        for (int t = 1; t <= TargetTrack.PREVIEW_TICKS; t++) {
            Vec3d moved = Entity.adjustMovementForCollisions(player, velocity, self, mc.world, List.of());
            if (moved.y > velocity.y + 1e-6) {
                break;
            }
            eye = eye.add(moved);
            self = self.offset(moved);
            Box box = Box.of(track.center(t), track.width(), track.height(), track.width());
            if (box.squaredMagnitude(eye) <= range * range
                    && ProjectilePath.clear(mc, eye, box.getCenter(), target)) {
                var area = new AimGuide.Area(box, t, 1 / (1 + track.spread(t)));
                return new AimGuide.Snapshot(null, area, null, null, target.getId(), track.estimate().snap());
            }
            if (!player.isGliding()) {
                velocity = LandingPhysics.nextVelocity(moved, player.getFinalGravity());
            }
        }
        return null;
    }

    private static Cue observe(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg) {
        Entity target = mc.crosshairTarget instanceof EntityHitResult hit ? hit.getEntity() : Targeting.lookAt(mc, 18);
        if (!(target instanceof LivingEntity living) || !Targeting.visible(mc, living, 18)) {
            return null;
        }
        if (player.isGliding() && (!cfg.elytraSwap || target.getY() >= player.getY() - 2)) {
            return null;
        }
        if (cfg.combatForecast) {
            forecast = project(mc, living);
        }
        if (player.isGliding()) {
            return Cue.DETACH;
        }
        if (!(mc.crosshairTarget instanceof EntityHitResult) || !player.canInteractWithEntity(target, 0)
                || !MaceEvaluator.canSmash(player, cfg) || player.isUsingItem()) {
            return Cue.WAIT;
        }
        if (living.isBlocking()) {
            return Cue.SHIELD;
        }
        if (!player.getMainHandStack().isOf(Items.MACE)) {
            MeleePlan plan = MeleePlan.choose(player, target, cfg);
            if (plan == null || plan.action() != MeleePlan.Action.MACE || SwapController.getInstance().holdsInventory()) {
                return Cue.WAIT;
            }
        }
        return Cue.READY;
    }
}
