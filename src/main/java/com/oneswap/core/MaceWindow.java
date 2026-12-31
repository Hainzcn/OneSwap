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

    public record Timing(double enter, double exit, double lead, boolean shield, boolean actual, boolean gliding,
                         double initialOpening) {
        public boolean inRange() {
            return enter == 0;
        }

        public double countdown(float progress) {
            return Math.max(0, enter - lead - progress);
        }

        public boolean warning(float progress) {
            return lead > 0 && !inRange() && countdown(progress) == 0;
        }

        public double opening(float progress) {
            double remaining = countdown(0);
            return remaining > 0 ? initialOpening * countdown(progress) / remaining : 0;
        }

        public float urgency(float progress) {
            return gliding && inRange() ? (float) Math.clamp(1 - (exit - progress) / 3, 0, 1) : 0;
        }
    }

    record Result(boolean ready, Map<UUID, Timing> windows, DiveForecast.Window assisted) {}

    private final MinecraftClient mc;
    private final OneSwapConfig cfg;
    private final Approach approach;
    private final boolean tracking;
    private final boolean armed;
    private final boolean assistDive;
    private MaceReach reach;
    private DiveForecast dive;

    MaceWindow(MinecraftClient mc, OneSwapConfig cfg, boolean assistDive) {
        this.mc = mc;
        this.cfg = cfg;
        var player = mc.player;
        this.assistDive = assistDive;
        boolean needed = cfg.maceGuide || player.isGliding() && assistDive;
        tracking = timeline.update(needed && PlayerPath.canFall(player) && descending(player));
        WeaponKind hand = tracking ? WeaponScanner.kindOf(player.getMainHandStack()) : WeaponKind.OTHER;
        armed = tracking && hasWeapon(player, cfg, hand);
        approach = new Approach(cfg.maceLeadMs / 50.0, hand, player.isGliding(), timeline.elapsed());
    }

    static boolean descending(PlayerEntity player) {
        return !player.isOnGround() && player.getVelocity().y < 0;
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

    private DiveForecast dive() {
        if (dive == null) dive = new DiveForecast(mc, cfg.fallThreshold);
        return dive;
    }

    boolean candidate(LivingEntity target) {
        if (!cfg.maceGuide || !target.canHit() || !armed && !target.isBlocking()) return false;
        var motion = Targeting.movement(target);
        if (mc.player.isGliding()) return dive().candidate(target.getBoundingBox(), motion);
        if (reach == null) reach = MaceReach.predict(mc, cfg.fallThreshold);
        return reach.inCylinder(target.getBoundingBox(), motion);
    }

    Result evaluate(List<TargetScan.Candidate> candidates, CombatScene previous, AimAssist.Focus assist) {
        var player = mc.player;
        if (!tracking || player.isUsingItem() || SwapController.getInstance().holdsInventory()) {
            return new Result(false, Map.of(), null);
        }
        boolean ready = false;
        var windows = new HashMap<UUID, Timing>();
        DiveForecast.Window assisted = null;
        for (var a : candidates) {
            boolean selected = assistDive && assist != null && assist.mode() == AimAssist.Mode.SMASH
                    && assist.matches(a.entity().getId(), a.id()) && player.isGliding();
            if (!a.visible() || !a.meleeCandidate() && !selected) continue;
            LivingEntity e = a.entity();
            MaceReach.Window window;
            if (player.isGliding()) {
                var option = dive().solve(e);
                if (option == null) continue;
                if (selected && dive.reliable(option, e)) assisted = option;
                window = new MaceReach.Window(option.firstDetach(), option.lastDetach());
            } else {
                var track = TargetTrack.get(mc, e);
                var box = e.getBoundingBox();
                window = reach.window(box, t -> t == 0 ? Vec3d.ZERO : track.centerAt(t).subtract(box.getCenter()),
                        (eye, center) -> ProjectilePath.clear(mc, eye, center, e));
            }
            if (!cfg.maceGuide || window == null) continue;
            var prior = previous != null && previous.tick() == player.age - 1 ? previous.byId().get(e.getId()) : null;
            Timing last = prior != null && prior.uuid().equals(a.id()) ? prior.details().timing() : null;
            Timing timing = approach.timing(window, e.isBlocking(), a.actual(), last);
            windows.put(a.id(), timing);
            if (armed && a.enemy() && a.actual() && !player.isGliding() && timing.inRange()) {
                ready = readyToSmash(player, e, cfg);
            }
        }
        return new Result(ready, Map.copyOf(windows), assisted);
    }

    record Approach(double lead, WeaponKind hand, boolean gliding, int elapsed) {
        Timing timing(MaceReach.Window window, boolean blocking, boolean actual, Timing last) {
            double remaining = Math.max(0, window.enter() - lead);
            double prior = last == null ? 0 : last.opening(1);
            double opening = remaining == 0 ? 0 : prior > 0 ? prior : remaining / (elapsed + remaining);
            return new Timing(window.enter(), window.exit(), lead, blocking && hand != WeaponKind.AXE,
                    actual, gliding, opening);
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
