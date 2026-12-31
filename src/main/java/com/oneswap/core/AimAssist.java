package com.oneswap.core;

import com.oneswap.OneSwapClient;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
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

    static final class Descent {
        private boolean attacked;

        void update(boolean falling) {
            if (!falling) attacked = false;
        }

        void strike() {
            attacked = true;
        }

        boolean ready(boolean gliding, boolean inReach) {
            return !attacked && !gliding && inReach;
        }
    }

    private static final Descent descent = new Descent();

    private AimAssist() {}

    public static void reset() {
        descent.update(false);
    }

    public static void onAttack(PlayerEntity player) {
        if (player == MinecraftClient.getInstance().player && MaceWindow.descending(player)) {
            descent.strike();
        }
    }

    public static boolean active(MinecraftClient mc, OneSwapConfig cfg) {
        return cfg.assistActive(OneSwapClient.assistKeyDown()) && CombatScene.active(mc)
                && mc.isWindowFocused() && mc.interactionManager != null;
    }

    static Mode mode(MinecraftClient mc, OneSwapConfig cfg) {
        if (!active(mc, cfg)) return null;
        var player = mc.player;
        if (player.isUsingItem()) return player.getActiveItem().isOf(Items.BOW) ? Mode.BOW : null;
        if (descent.attacked || !MaceWindow.descending(player) || !MaceWindow.canFall(player)) return null;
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

    public static void tick(MinecraftClient mc) {
        descent.update(mc.player != null && MaceWindow.descending(mc.player));
        var target = resolve(mc, Mode.SMASH);
        if (target == null) return;
        if (!descent.ready(mc.player.isGliding(), reachable(mc, target))) return;
        SwapController.getInstance().assistedClick(mc, target);
    }
}
