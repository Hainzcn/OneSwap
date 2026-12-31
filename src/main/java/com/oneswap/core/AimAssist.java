package com.oneswap.core;

import com.oneswap.OneSwapClient;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** 每次出手只复核已标出的目标。滑翔与收翼属于同一次下降，松开辅助键不重置攻击次数。 */
public final class AimAssist {
    public enum Mode { BOW, SMASH }

    static boolean freeSmash(Mode mode, OneSwapConfig cfg) {
        return mode == Mode.SMASH && !cfg.assistKeyRequired;
    }

    public record Focus(Mode mode, UUID target, int entityId) {
        public boolean matches(int id, UUID uuid) {
            return entityId == id && target.equals(uuid);
        }
    }

    enum Action { NONE, DETACH, STRIKE }

    private record Equipment(int slot, ItemStack weapon, ItemStack chest) {
        static Equipment capture(PlayerEntity player) {
            return new Equipment(player.getInventory().getSelectedSlot(), player.getMainHandStack().copy(),
                    player.getEquippedStack(EquipmentSlot.CHEST).copy());
        }

        boolean matches(PlayerEntity player) {
            return slot == player.getInventory().getSelectedSlot() && ItemStack.areEqual(weapon, player.getMainHandStack())
                    && ItemStack.areEqual(chest, player.getEquippedStack(EquipmentSlot.CHEST));
        }
    }

    /** 自动收翼后只允许原目标在本次下降的预计窗口内接受一次辅助单击。 */
    static final class Descent {
        private boolean finished;
        private Focus waiting;
        private int sentAt;
        private int deadline;
        private Equipment equipment;

        void update(boolean falling) {
            if (!falling) {
                finished = false;
                waiting = null;
                equipment = null;
            }
        }

        void finish() {
            finished = true;
            waiting = null;
            equipment = null;
        }

        Action decide(int tick, Focus target, DiveForecast.Window window, boolean manual, boolean automatic,
                      boolean gliding, boolean equipped, boolean prepared, boolean reachable) {
            if (finished) return Action.NONE;
            if (manual && (automatic || waiting != null)) {
                finish();
                return Action.NONE;
            }
            if (waiting != null) {
                if (!waiting.equals(target) || !automatic || !prepared || equipped || tick > deadline
                        || gliding && tick - sentAt > 5) {
                    finish();
                    return Action.NONE;
                }
                if (tick <= sentAt || gliding || !reachable) return Action.NONE;
                finish();
                return Action.STRIKE;
            }
            if (target == null || target.mode != Mode.SMASH) return Action.NONE;
            if (!gliding) return reachable ? Action.STRIKE : Action.NONE;
            if (!automatic || !equipped || !prepared || window == null || window.detachIn() != 0
                    || !target.matches(window.entityId(), window.target())
                    || window.enter() < DiveForecast.EQUIP_TICKS || window.exit() < window.enter()) return Action.NONE;
            waiting = target;
            sentAt = tick;
            deadline = tick + (int) Math.ceil(window.exit());
            return Action.DETACH;
        }
    }

    private static final Descent descent = new Descent();

    private AimAssist() {}

    public static void reset() {
        descent.update(false);
    }

    public static void onAttack(PlayerEntity player) {
        if (player == MinecraftClient.getInstance().player && MaceWindow.descending(player)) {
            descent.finish();
        }
    }

    public static boolean active(MinecraftClient mc, OneSwapConfig cfg) {
        return cfg.assistActive(OneSwapClient.assistKeyDown()) && CombatScene.active(mc)
                && mc.isWindowFocused() && !mc.isPaused() && mc.interactionManager != null;
    }

    static Mode mode(MinecraftClient mc, OneSwapConfig cfg) {
        if (!active(mc, cfg)) return null;
        var player = mc.player;
        if (player.isUsingItem()) return player.getActiveItem().isOf(Items.BOW) ? Mode.BOW : null;
        if (descent.finished || !MaceWindow.descending(player) || !MaceWindow.canFall(player)) return null;
        var held = player.getMainHandStack();
        var hand = WeaponScanner.kindOf(held);
        boolean rocket = player.isGliding() && held.isOf(Items.FIREWORK_ROCKET);
        return hand == WeaponKind.MACE || hand.isSwordOrAxe() || rocket ? Mode.SMASH : null;
    }

    static TargetScan.Candidate select(List<TargetScan.Candidate> candidates, Set<UUID> locks, UUID prior,
                                       Mode mode, OneSwapConfig cfg, Predicate<TargetScan.Candidate> reachable) {
        boolean free = freeSmash(mode, cfg);
        Comparator<TargetScan.Candidate> order = free
                ? Comparator.comparingDouble(TargetScan.Candidate::distance).thenComparing(TargetScan.Candidate::id)
                : Comparator.comparingDouble(TargetScan.Candidate::angle).thenComparing(a -> !a.hovered())
                        .thenComparingDouble(TargetScan.Candidate::distance).thenComparing(TargetScan.Candidate::id);
        TargetScan.Candidate best = null;
        int bestRank = Integer.MAX_VALUE;
        for (var a : candidates) {
            boolean locked = locks.contains(a.id());
            if (!a.enemy() || !a.visible() || !(a.red() || locked) || !free && a.angle() > cfg.assistAngle) continue;
            int rank = locked ? 0 : a.id().equals(prior) ? 1 : 2;
            if (free && !reachable.test(a)) rank += 3;
            if (rank < bestRank || rank == bestRank && order.compare(a, best) < 0) {
                bestRank = rank;
                best = a;
            }
        }
        return best;
    }

    static TargetScan.Candidate acquire(MinecraftClient mc, Mode mode, List<TargetScan.Candidate> candidates,
                                        Set<UUID> locks, CombatScene previous, OneSwapConfig cfg) {
        if (mode == null) return null;
        Focus last = previous == null ? null : previous.assist();
        return select(candidates, locks, last != null && last.mode == mode ? last.target : null,
                mode, cfg, a -> reachable(mc, a.entity()));
    }

    private static boolean reachable(MinecraftClient mc, LivingEntity target) {
        return target.canHit() && mc.player.canInteractWithEntity(target, 0)
                && ProjectilePath.clear(mc, mc.player.getEyePos(), target.getBoundingBox().getCenter(), target);
    }

    private static LivingEntity resolve(MinecraftClient mc, Mode requested) {
        var scene = AimGuide.current();
        var focus = scene == null ? null : scene.assist();
        var cfg = OneSwapConfig.get();
        if (focus == null || focus.mode != requested || mode(mc, cfg) != requested || scene.tick() != mc.player.age) return null;
        var self = mc.player;
        if (!(mc.world.getEntityById(focus.entityId) instanceof LivingEntity target)
                || !focus.matches(target.getId(), target.getUuid()) || !TargetScan.renderable(mc, target)
                || !Targeting.opponent(self, target) || !target.canHit()) return null;
        boolean manual = target instanceof PlayerEntity player && EnemyMarks.preferred(player);
        boolean locked = TargetLock.current(mc).contains(focus.target);
        if (!MarkerPolicy.allowed(mc, target, locked) || !locked && !TargetScan.red(target, manual, cfg)) return null;
        var box = target.getBoundingBox();
        var eye = self.getEyePos();
        if (!freeSmash(requested, cfg) && Targeting.angle(eye, self.getRotationVector(), box) > cfg.assistAngle) return null;
        if (!Targeting.open(mc, eye, box.getCenter())) return null;
        return target;
    }

    static ArrowAim.Prediction bowPrediction(MinecraftClient mc, RangedShot shot, LivingEntity target) {
        return ArrowAim.solve(mc, shot, target, ProjectilePath.ranged(mc, target, false));
    }

    public static void release(PlayerEntity player, Runnable original) {
        var mc = MinecraftClient.getInstance();
        var shot = player == mc.player && player.isUsingItem() && OneSwapConfig.get().hudActive()
                ? RangedShot.equipped(mc.player) : null;
        if (shot == null || shot.projectile().speed() <= 0) {
            original.run();
            return;
        }
        var target = shot.weapon() == RangedShot.Weapon.BOW && !mc.options.useKey.isPressed()
                ? resolve(mc, Mode.BOW) : null;
        var aim = target == null ? null : bowPrediction(mc, shot, target);
        if (aim == null) {
            AttackMemory.rememberShot(mc);
            original.run();
            return;
        }
        AttackMemory.INSTANCE.intent(target.getUuid(), player.age);
        CombatInteraction.withLook(mc.player, HotbarUse.Aim.toward(aim.solution().direction()), original);
    }

    private static boolean prepared(MinecraftClient mc, OneSwapConfig cfg, LivingEntity target) {
        var player = mc.player;
        var stack = player.getMainHandStack();
        var hand = WeaponScanner.kindOf(stack);
        if (mc.interactionManager.isBreakingBlock() || mc.options.attackKey.isPressed()
                || !stack.isItemEnabled(mc.world.getEnabledFeatures()) || player.isBelowMinimumAttackCharge(stack, 0)
                || hand != WeaponKind.MACE && !hand.isSwordOrAxe() || !MaceWindow.hasWeapon(player, cfg, hand)) return false;
        if (descent.waiting != null) {
            return descent.equipment != null && descent.equipment.matches(player)
                    && OffhandCoordinator.allowsFollowUp(mc);
        }
        return OffhandCoordinator.allowsAutomaticDetach(mc) && ProjectilePath.clear(mc, player.getEyePos(),
                target.getBoundingBox().getCenter(), target);
    }

    public static void tick(MinecraftClient mc, DiveForecast.Window window, boolean manualArmor) {
        var player = mc.player;
        boolean falling = player != null && MaceWindow.descending(player);
        descent.update(falling);
        if (!falling || descent.finished) return;
        var cfg = OneSwapConfig.get();
        var target = resolve(mc, Mode.SMASH);
        var focus = target == null ? null : AimGuide.current().assist();
        boolean automatic = cfg.canAssistDetach(OneSwapClient.assistKeyDown());
        boolean ready = automatic && target != null && (descent.waiting != null || window != null && window.detachIn() == 0)
                && prepared(mc, cfg, target);
        boolean inReach = target != null && !player.isGliding() && reachable(mc, target)
                && (descent.waiting == null || player.getPose() == EntityPose.STANDING && MaceEvaluator.canSmash(player, cfg));
        switch (descent.decide(player.age, focus, window, manualArmor, automatic, player.isGliding(),
                ElytraSwapper.wears(player), ready, inReach)) {
            case DETACH -> {
                if (ElytraSwapper.unequip(mc) == ElytraSwapper.Result.SWAPPED) {
                    descent.equipment = Equipment.capture(player);
                } else {
                    descent.finish();
                }
            }
            case STRIKE -> SwapController.getInstance().assistedClick(mc, target);
            case NONE -> { }
        }
    }
}
