package com.oneswap.core;

import com.oneswap.config.ActionTiming;
import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.OffhandState.Need;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.Items;

import java.util.List;

/** 所有副手 SWAP 的唯一提交入口。烟花点火与图腾激活仍归各自的输入或事件处理器。 */
public final class OffhandCoordinator {
    static final class Danger {
        private boolean urgent;
        private int shieldUntil;

        Need choose(OneSwapConfig cfg, int tick, double health, boolean lethal, boolean threat,
                    boolean refill, boolean awaitingRefill, boolean fireworks, boolean hasTotem, Need owner) {
            if (!cfg.smartActive() || !cfg.smartTotem) urgent = false;
            else if (lethal || health <= cfg.smartLowHealth) urgent = true;
            else if (health >= Math.max(cfg.smartRecoverHealth, cfg.smartLowHealth + 1)) urgent = false;
            if (!cfg.smartActive() || !cfg.smartShield) shieldUntil = 0;
            else if (threat) shieldUntil = tick + 4;
            if (refill) return Need.REFILL;
            if (awaitingRefill) return Need.NONE;
            if (urgent && hasTotem) return Need.TOTEM;
            if (urgent && owner == Need.SHIELD) return Need.SHIELD;
            if (fireworks) return Need.FIREWORK;
            return tick < shieldUntil ? Need.SHIELD : Need.NONE;
        }
    }

    private static OffhandState state = new OffhandState();
    private static Danger danger = new Danger();
    private static boolean pendingEmergency;
    private static int detached = -1;

    private OffhandCoordinator() {}

    public static void reset() {
        state = new OffhandState();
        danger = new Danger();
        pendingEmergency = false;
        detached = -1;
        GlideFirework.getInstance().reset();
        TotemRefill.reset();
    }

    public static void fireworkUsed() {
        state.consumed(Need.FIREWORK);
    }

    static void totemUsed() {
        state.consumed(Need.TOTEM);
    }

    public static void manualChange() {
        state.manual();
        pendingEmergency = false;
        GlideFirework.getInstance().stop();
        TotemRefill.reset();
    }

    static boolean reserved(int index) {
        return state.reserved() == index;
    }

    static boolean busy(MinecraftClient mc) {
        var p = mc.player;
        return p == null || mc.interactionManager == null || mc.currentScreen != null || p.isUsingItem()
                || p.currentScreenHandler != p.playerScreenHandler || !p.playerScreenHandler.getCursorStack().isEmpty()
                || SwapController.getInstance().holdsInventory() || ReturnScheduler.pending() || HotbarUse.usedThisTick();
    }

    private static boolean exchange(MinecraftClient mc, int index) {
        var p = mc.player;
        if (busy(mc) || index == p.getInventory().getSelectedSlot()) return false;
        int slot = SlotLookup.screenSlot(p.playerScreenHandler, p.getInventory(), index);
        return slot >= 0 && InventorySwapper.swapWithOffhand(mc, p, p.playerScreenHandler, slot);
    }

    static boolean beforeDetach(MinecraftClient mc) {
        GlideFirework.getInstance().stop();
        detached = mc.player.age;
        return state.releaseFirework(mc.player.getInventory(), index -> exchange(mc, index));
    }

    static boolean allowsAutomaticDetach(MinecraftClient mc) {
        return !pendingEmergency && !state.paused() && detached != mc.player.age && !busy(mc);
    }

    public static void tick(MinecraftClient mc, boolean manual, List<ProjectileForecast.Prediction> paths) {
        var p = mc.player;
        if (p == null || mc.world == null || !p.isAlive() || p.isSpectator()) {
            reset();
            return;
        }
        if (mc.isPaused()) return;
        var cfg = OneSwapConfig.get();
        var inventory = p.getInventory();
        var escort = GlideFirework.getInstance();
        boolean blocked = busy(mc);
        boolean rocket = detached != p.age && escort.requested(mc, p, cfg);
        if (rocket && cfg.smartActive() && !cfg.smartFirework
                && (state.owner() == Need.FIREWORK || !p.getOffHandStack().isOf(Items.FIREWORK_ROCKET))) {
            escort.stop();
            rocket = false;
        }
        boolean refill = TotemRefill.requested(mc, manual, blocked || state.paused() || state.settling()
                || state.owner() == Need.FIREWORK || rocket && !p.getOffHandStack().isEmpty());
        double hp = p.getHealth() + p.getAbsorptionAmount();
        boolean smart = cfg.smartActive() && !blocked && mc.isWindowFocused();
        boolean lethal = smart && cfg.smartTotem && (fallRisk(mc, cfg, hp) || paths.stream()
                .anyMatch(hit -> hit.credible() && hit.risk() == ProjectileForecast.Risk.DIRECT && incomingDamage(p, hit) >= hp));
        boolean threat = smart && cfg.smartShield && (paths.stream().anyMatch(hit -> hit.credible()
                && hit.risk() == ProjectileForecast.Risk.DIRECT) || meleeThreat(mc, cfg));
        boolean hasTotem = cfg.smartActive() && cfg.smartTotem && state.available(inventory, Need.TOTEM);
        var need = danger.choose(cfg, p.age, hp, lethal, threat, refill,
                TotemRefill.pending() && p.getOffHandStack().isEmpty(), rocket, hasTotem, state.owner());
        if (rocket && need != Need.FIREWORK) escort.stop();
        boolean wait = blocked || cfg.smartActive() && !mc.isWindowFocused() || detached == p.age;
        var result = state.tick(inventory, need, wait, System.nanoTime(), () -> ActionTiming.UTILITY.sampleMs(cfg),
                index -> exchange(mc, index));
        pendingEmergency = (need == Need.TOTEM || need == Need.REFILL) && result != OffhandState.Result.READY;
        if (refill) TotemRefill.complete(mc, result);
        if (need == Need.FIREWORK) {
            if (result == OffhandState.Result.READY) {
                escort.fire(mc, p);
            } else if (result != OffhandState.Result.WAIT) {
                escort.stop();
            }
        }
    }

    private static boolean meleeThreat(MinecraftClient mc, OneSwapConfig cfg) {
        var player = mc.player;
        for (var e : mc.world.getEntitiesByClass(LivingEntity.class, player.getBoundingBox().expand(4),
                target -> ThreatTracker.isThreat(target, player, cfg.hostilePlayerTracking)
                        || DamageLedger.INSTANCE.attackedBy(target.getUuid()))) {
            if (Targeting.opponent(player, e) && !e.isInvisibleTo(player) && player.canSee(e)
                    && e.getBoundingBox().squaredMagnitude(player.getEyePos()) <= 12.25) return true;
        }
        return false;
    }

    private static double incomingDamage(ClientPlayerEntity player, ProjectileForecast.Prediction hit) {
        float raw = switch (hit.kind()) {
            case TRIDENT -> 8;
            case ARROW -> (float) Math.ceil(hit.speed() * 2);
            case WIND -> 1;
            case PEARL -> 0;
        };
        return MaceEvaluator.afterArmor(raw, MaceEvaluator.Target.of(player), 0)
                * MaceEvaluator.Target.reductionOf(player, true);
    }

    private static boolean fallRisk(MinecraftClient mc, OneSwapConfig cfg, double health) {
        var p = mc.player;
        if (p.isGliding() || !MaceWindow.descending(p) || !MaceWindow.canFall(p) || p.isInCreativeMode()
                || p.hasStatusEffect(StatusEffects.SLOW_FALLING) || p.hasStatusEffect(StatusEffects.LEVITATION)) return false;
        var path = PlayerPath.of(mc);
        for (int t = 1; t <= 10; t++) {
            var f = path.at(t);
            if (!f.reliable()) return false;
            if (!f.grounded()) continue;
            double drop = p.fallDistance + p.getY() - f.feet().y;
            return Math.ceil(drop - p.getSafeFallDistance()) >= health
                    && (!cfg.autoLanding() || LandingAssist.predict(mc, cfg.landingMode) == null);
        }
        return false;
    }
}
