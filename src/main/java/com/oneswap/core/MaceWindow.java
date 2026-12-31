package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffects;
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
    static final class Timeline {
        private int elapsed = -1;
        private boolean attacked;

        boolean update(boolean descending) {
            if (!descending) {
                clear();
                return false;
            }
            if (attacked) return false;
            elapsed++;
            return true;
        }

        int elapsed() {
            return elapsed;
        }

        void strike() {
            attacked = true;
        }

        void clear() {
            elapsed = -1;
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

    record Result(boolean ready, Map<UUID, Timing> windows, DiveForecast.Preview preview,
                  DiveForecast.Window assisted) {}

    private final MinecraftClient mc;
    private final OneSwapConfig cfg;
    private final Approach approach;
    private final boolean tracking;
    private final boolean armed;
    private final boolean assistDive;
    private MaceReach reach;

    MaceWindow(MinecraftClient mc, OneSwapConfig cfg, boolean assistDive) {
        this.mc = mc;
        this.cfg = cfg;
        var player = mc.player;
        this.assistDive = assistDive;
        boolean needed = cfg.maceGuide || player.isGliding() && (cfg.divePreview || assistDive);
        tracking = timeline.update(needed && canFall(player) && descending(player));
        WeaponKind hand = tracking ? WeaponScanner.kindOf(player.getMainHandStack()) : WeaponKind.OTHER;
        armed = tracking && hasWeapon(player, cfg, hand);
        approach = new Approach(cfg.maceLeadMs / 50.0, hand, player.isGliding(), timeline.elapsed());
    }

    static boolean descending(PlayerEntity player) {
        return !player.isOnGround() && player.getVelocity().y < 0;
    }

    static boolean canFall(ClientPlayerEntity player) {
        return !player.isTouchingWater() && !player.isInLava() && !player.hasVehicle()
                && !player.getAbilities().flying && !player.isClimbing()
                && !player.hasStatusEffect(StatusEffects.SLOW_FALLING) && !player.hasStatusEffect(StatusEffects.LEVITATION);
    }

    public static void recordAttack() {
        timeline.strike();
    }

    static void reset() {
        timeline.clear();
    }

    boolean tracking() {
        return tracking;
    }

    Vec3d candidateMotion(LivingEntity target) {
        if (!cfg.maceGuide && !cfg.divePreview || !armed && !target.isBlocking() && !cfg.divePreview) return null;
        if (reach == null) reach = MaceReach.predict(mc, cfg.fallThreshold);
        Vec3d motion = Targeting.movement(target);
        return reach.inCylinder(target.getBoundingBox(), motion) ? motion : null;
    }

    Result evaluate(List<TargetScan.Candidate> candidates, CombatScene previous, AimAssist.Focus assist) {
        var player = mc.player;
        boolean ready = false;
        var windows = new HashMap<UUID, Timing>();
        boolean available = !player.isUsingItem() && !SwapController.getInstance().holdsInventory();
        var dive = tracking && player.isGliding() && (reach != null || cfg.divePreview || assistDive && assist != null)
                ? new DiveForecast(mc, cfg.fallThreshold) : null;
        DiveForecast.Window assisted = null, display = null;
        for (var a : candidates) {
            boolean selected = assist != null && assist.mode() == AimAssist.Mode.SMASH
                    && assist.matches(a.entity().getId(), a.id());
            if (!a.visible() || a.meleeMotion() == null && !(selected && dive != null)) continue;
            LivingEntity e = a.entity();
            MaceReach.Window window = null;
            if (available && dive != null) {
                var option = dive.solve(e);
                if (option != null) {
                    if (selected && assistDive && dive.reliable(option, e)) assisted = option;
                    if (display == null || a.actual() || option.detachIn() < display.detachIn()) display = option;
                    window = new MaceReach.Window(option.detachIn(), option.exit());
                }
            } else if (available && reach != null) {
                var track = TargetTrack.get(mc, e);
                var box = e.getBoundingBox();
                window = reach.window(box, t -> track.centerAt(t).subtract(box.getCenter()),
                        (eye, center) -> ProjectilePath.clear(mc, eye, center, e));
            }
            if (!cfg.maceGuide && !(cfg.divePreview && dive != null)) continue;
            var prior = previous != null && previous.tick() == player.age - 1 ? previous.byId().get(e.getId()) : null;
            Timing last = prior != null && prior.uuid().equals(a.id()) ? prior.timing() : null;
            Timing timing = approach.timing(window, e.isBlocking(), a.actual(), last);
            windows.put(a.id(), timing);
            if (available && armed && a.enemy() && a.actual() && !player.isGliding()) {
                ready = readyToSmash(player, e, cfg);
            }
        }
        var preview = cfg.divePreview && dive != null ? dive.preview(assisted != null ? assisted : display) : null;
        return new Result(ready, Map.copyOf(windows), preview, assisted);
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

    static boolean hasWeapon(ClientPlayerEntity player, OneSwapConfig cfg, WeaponKind source) {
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
            if (inventory.getStack(i).isOf(Items.MACE) && !OffhandCoordinator.reserved(i)
                    && inventory.getStack(i).isItemEnabled(player.getEntityWorld().getEnabledFeatures())) {
                return true;
            }
        }
        return false;
    }

    private static boolean readyToSmash(ClientPlayerEntity player, LivingEntity target, OneSwapConfig cfg) {
        if (target.isBlocking() || !player.canInteractWithEntity(target, 0) || !MaceEvaluator.canSmash(player, cfg)) {
            return false;
        }
        if (player.getMainHandStack().isOf(Items.MACE)) return true;
        MeleePlan plan = MeleePlan.choose(player, target, cfg);
        return plan != null && plan.action() == MeleePlan.Action.MACE;
    }
}
