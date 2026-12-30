package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Items;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 只观察本次下落。实际发出重锤攻击后停止提示，不能从客户端推断服务端伤害。 */
public final class MaceWindow {
    public enum Cue { WAIT, READY, MISSED, SHIELD, DETACH }

    static final class Timeline {
        private int elapsed;
        private int recent;
        private int missed;
        private boolean attacked;

        Cue update(boolean grounded, boolean descending, Cue visible) {
            if (grounded) {
                elapsed = 0;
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
            elapsed++;
            recent = visible == Cue.READY ? 4 : Math.max(0, recent - 1);
            return visible;
        }

        void strike() {
            attacked = true;
        }

        void clear() {
            elapsed = 0;
            recent = 0;
            missed = 0;
            attacked = false;
        }
    }

    private static final Timeline timeline = new Timeline();

    public record Timing(double enter, double lead, boolean shield, boolean actual, boolean gliding,
                         double initialOpening) {
        public boolean inRange() {
            return enter == 0;
        }

        public double countdown(float progress) {
            return Math.max(0, enter - lead - progress);
        }

        public double opening(float progress) {
            if (!Double.isFinite(enter)) return 1;
            double remaining = countdown(0);
            return remaining > 0 ? initialOpening * countdown(progress) / remaining : 0;
        }

        public boolean signal(float progress) {
            return inRange() || lead > 0 && countdown(progress) == 0;
        }
    }

    record Result(Cue cue, Map<UUID, Timing> windows) {}

    private final MinecraftClient mc;
    private final OneSwapConfig cfg;
    private final Approach approach;
    private final boolean descending;
    private final boolean armed;
    private MaceReach reach;

    MaceWindow(MinecraftClient mc, OneSwapConfig cfg) {
        this.mc = mc;
        this.cfg = cfg;
        var player = mc.player;
        boolean active = cfg.maceGuide && canFall(player);
        if (!active) reset();
        descending = active && descending(player);
        WeaponKind hand = descending ? WeaponScanner.kindOf(player.getMainHandStack()) : WeaponKind.OTHER;
        armed = descending && hasWeapon(player, cfg, hand);
        approach = new Approach(cfg.maceLeadMs / 50.0, hand, player.isGliding(), timeline.elapsed);
    }

    static boolean descending(PlayerEntity player) {
        return !player.isOnGround() && player.getVelocity().y < 0;
    }

    static boolean canFall(ClientPlayerEntity player) {
        return !player.isTouchingWater() && !player.hasVehicle() && !player.getAbilities().flying && !player.isClimbing();
    }

    public static void recordAttack() {
        timeline.strike();
    }

    static void reset() {
        timeline.clear();
    }

    boolean tracking() {
        return descending && !timeline.attacked;
    }

    Vec3d candidateMotion(LivingEntity target) {
        if (!armed && !target.isBlocking()) return null;
        if (reach == null) reach = MaceReach.predict(mc, cfg.fallThreshold);
        Vec3d motion = Targeting.movement(target);
        return reach.inCylinder(target.getBoundingBox(), motion) ? motion : null;
    }

    Result evaluate(List<TargetScan.Candidate> candidates, CombatScene previous) {
        var player = mc.player;
        if (reach == null) return new Result(timeline.update(player.isOnGround(), descending, null), Map.of());
        Cue observed = null;
        var windows = new HashMap<UUID, Timing>();
        boolean available = !player.isUsingItem() && !SwapController.getInstance().holdsInventory();
        for (var a : candidates) {
            if (a.meleeMotion() == null || !a.visible()) continue;
            LivingEntity e = a.entity();
            var window = available ? reach.window(e.getBoundingBox(), a.meleeMotion(),
                    (eye, center) -> ProjectilePath.clear(mc, eye, center, e)) : null;
            var prior = previous != null && previous.tick() == player.age - 1 ? previous.byId().get(e.getId()) : null;
            Timing last = prior != null && prior.uuid().equals(a.id()) ? prior.timing() : null;
            Timing timing = approach.timing(window, e.isBlocking(), a.actual(), last);
            windows.put(a.id(), timing);
            if (!armed || !a.enemy()) continue;
            if (timing.gliding()) {
                if (cfg.elytraSwap && (a.actual() || a.hovered()) && timing.signal(0)) observed = Cue.DETACH;
            } else if (a.actual()) {
                observed = observe(player, e, cfg);
            }
        }
        return new Result(timeline.update(player.isOnGround(), descending, observed), Map.copyOf(windows));
    }

    record Approach(double lead, WeaponKind hand, boolean gliding, int elapsed) {
        Timing timing(MaceReach.Window window, boolean blocking, boolean actual, Timing last) {
            boolean shield = blocking && hand != WeaponKind.AXE;
            if (window == null || !canSignal(window, last)) {
                return new Timing(Double.POSITIVE_INFINITY, lead, shield, actual, gliding, 1);
            }
            double remaining = Math.max(0, window.enter() - lead);
            double opening = 0;
            if (remaining > 0) {
                // 续发烟花、转向或收翼改变预计抵达时刻，沿用上一刻末的开度，只重算剩余行程的速度。
                double prior = last != null && Double.isFinite(last.enter) ? last.opening(1) : 0;
                opening = prior > 0 ? prior : remaining / (elapsed + remaining);
            }
            return new Timing(window.enter(), lead, shield, actual, gliding, opening);
        }

        private boolean canSignal(MaceReach.Window window, Timing last) {
            if (window.enter() == 0 || lead <= window.exit()) return true;
            // 短窗口一旦发出预告，反应时间越过窗口末端时不撤回同一次预告。
            return last != null && !last.inRange() && last.signal(1) && window.enter() <= lead;
        }
    }

    private static boolean hasWeapon(ClientPlayerEntity player, OneSwapConfig cfg, WeaponKind source) {
        if (source == WeaponKind.MACE) {
            return true;
        }
        boolean boosting = player.isGliding() && player.getMainHandStack().isOf(Items.FIREWORK_ROCKET);
        if (!boosting && !MeleePlan.allowsMace(source, cfg)) {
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
