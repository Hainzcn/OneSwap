package com.oneswap.core;

import com.oneswap.config.ActionTiming;
import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.OffhandState.Need;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.util.math.BlockPos;

import java.util.List;

/** 所有副手 SWAP 的唯一提交入口。烟花点火与图腾激活仍归各自的输入或事件处理器。 */
public final class OffhandCoordinator {
    static final class Danger {
        private boolean urgent;
        private int shieldUntil;

        Need choose(OneSwapConfig cfg, int tick, double health, boolean lethal, boolean threat,
                    Need request, boolean hasTotem, boolean holdingShield) {
            if (!cfg.smartActive() || !cfg.smartTotem) urgent = false;
            else if (lethal || health <= cfg.smartLowHealth) urgent = true;
            else if (health >= Math.max(cfg.smartRecoverHealth, cfg.smartLowHealth + 1)) urgent = false;
            if (!cfg.smartActive() || !cfg.smartShield) shieldUntil = 0;
            else if (threat) shieldUntil = tick + 4;
            if (request == Need.REFILL) return request;
            if (urgent && hasTotem) return Need.TOTEM;
            if (urgent && holdingShield) return Need.SHIELD;
            if (request == Need.FIREWORK) return request;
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

    static boolean allowsFirework(ClientPlayerEntity player, OneSwapConfig cfg) {
        return !cfg.smartActive() || cfg.smartFirework
                || state.owner() != Need.FIREWORK && Need.FIREWORK.matches(player.getOffHandStack());
    }

    static boolean reserved(int index) {
        return state.protects(index);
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
        if (state.owner() == Need.FIREWORK && busy(mc)) return false;
        return state.releaseFirework(mc.player.getInventory(), index -> exchange(mc, index));
    }

    static boolean allowsAutomaticDetach(MinecraftClient mc) {
        return !state.settling() && allowsFollowUp(mc);
    }

    static boolean allowsFollowUp(MinecraftClient mc) {
        return !pendingEmergency && !state.activating() && !state.paused() && detached != mc.player.age && !busy(mc);
    }

    /** 先结算副手，待本刻收翼决策完成后才允许仍然有效的护航会话点火。 */
    public static Runnable tick(MinecraftClient mc, boolean manual, List<ProjectileForecast.Prediction> paths) {
        var p = mc.player;
        if (p == null || mc.world == null || !p.isAlive() || p.isSpectator()) {
            reset();
            return null;
        }
        if (mc.isPaused()) return null;
        var cfg = OneSwapConfig.get();
        var inventory = p.getInventory();
        var escort = GlideFirework.getInstance();
        boolean blocked = busy(mc);
        boolean rocket = detached != p.age && escort.requested(mc, p, cfg);
        boolean refill = TotemRefill.requested(mc, manual, blocked || state.paused() || state.settling()
                || state.owner() == Need.FIREWORK || rocket && !p.getOffHandStack().isEmpty());
        double hp = p.getHealth() + p.getAbsorptionAmount();
        boolean smart = cfg.smartActive() && !blocked && mc.isWindowFocused();
        boolean lethal = smart && cfg.smartTotem && (fallRisk(mc, cfg, hp) || paths.stream()
                .anyMatch(hit -> hit.credible() && hit.risk() == ProjectileForecast.Risk.DIRECT && incomingDamage(p, hit) >= hp));
        boolean threat = smart && cfg.smartShield && (paths.stream().anyMatch(hit -> hit.credible()
                && hit.risk() == ProjectileForecast.Risk.DIRECT) || meleeThreat(mc, cfg));
        boolean hasTotem = cfg.smartActive() && cfg.smartTotem && state.available(inventory, Need.TOTEM);
        var request = refill ? Need.REFILL : rocket ? Need.FIREWORK : Need.NONE;
        boolean holdingShield = Need.SHIELD.matches(p.getOffHandStack()) && (cfg.smartShield || state.owner() != Need.SHIELD);
        var need = danger.choose(cfg, p.age, hp, lethal, threat, request, hasTotem, holdingShield);
        if (rocket && need != Need.FIREWORK) escort.stop();
        boolean awaitingRefill = TotemRefill.pending() && state.owner() != Need.FIREWORK
                && (p.getOffHandStack().isEmpty() || Need.TOTEM.matches(p.getOffHandStack()));
        boolean wait = blocked || awaitingRefill || cfg.smartActive() && !mc.isWindowFocused() || detached == p.age;
        var result = state.tick(inventory, need, wait, System.nanoTime(), () -> ActionTiming.UTILITY.sampleMs(cfg),
                index -> exchange(mc, index));
        pendingEmergency = awaitingRefill || (need == Need.TOTEM || need == Need.REFILL) && result != OffhandState.Result.READY;
        if (refill) TotemRefill.complete(mc, result);
        if (need == Need.FIREWORK) {
            if (result == OffhandState.Result.READY) return () -> escort.fire(mc, p);
            if (result != OffhandState.Result.WAIT) escort.stop();
        }
        return null;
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
            case WIND, BREEZE -> 1;
            case SMALL_FIREBALL -> 5;
            case FIREBALL -> 6;
            case PEARL, POTION -> 0;
        };
        var target = MaceEvaluator.Target.of(player, MaceEvaluator.Damage.PROJECTILE);
        return MaceEvaluator.afterArmor(raw, target, 0) * target.reduction();
    }

    private static boolean fallRisk(MinecraftClient mc, OneSwapConfig cfg, double health) {
        var p = mc.player;
        if (p.isGliding() || !MaceWindow.descending(p) || !PlayerPath.canFall(p) || p.isInCreativeMode()) return false;
        var landing = PlayerPath.of(mc).landing(10);
        if (landing == null) return false;
        var ground = mc.world.getBlockState(BlockPos.ofFloored(landing.feet().add(0, -0.01, 0)));
        if (ground.isOf(Blocks.POWDER_SNOW) || ground.isOf(Blocks.SLIME_BLOCK)) return false;
        double distance = p.fallDistance + landing.drop();
        if (ground.getBlock() instanceof BedBlock) distance *= 0.5;
        double multiplier = p.getAttributeValue(EntityAttributes.FALL_DAMAGE_MULTIPLIER);
        if (ground.isOf(Blocks.HAY_BLOCK) || ground.isOf(Blocks.HONEY_BLOCK)) multiplier *= 0.2F;
        int raw = LandingPhysics.damage(distance, p.getAttributeValue(EntityAttributes.SAFE_FALL_DISTANCE), multiplier);
        return raw >= health && raw * MaceEvaluator.Target.reductionOf(p, MaceEvaluator.Damage.FALL) >= health
                && (!cfg.autoLanding() || LandingAssist.predict(mc, cfg.landingMode) == null);
    }
}
