package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 记录本地的攻击选择与来自服务端的伤害事件。记忆用于选敌和方框强调，不改变红名或交互对象。 */
public final class AttackMemory {
    static final AttackMemory INSTANCE = new AttackMemory();
    private final Map<UUID, Integer> attacks = new HashMap<>();
    private final Map<UUID, Integer> hits = new HashMap<>();

    void intent(UUID id, int tick) { attacks.put(id, tick); }
    void damage(UUID id, int tick) { hits.put(id, tick); }

    double strength(UUID id, int tick) {
        return Math.max(decay(attacks.get(id), tick, 40) * 0.8, decay(hits.get(id), tick, 80));
    }

    private static double decay(Integer start, int tick, int duration) {
        return start == null || tick < start ? 0 : Math.max(0, 1 - (tick - start) / (double) duration);
    }

    void prune(int tick) {
        attacks.values().removeIf(start -> tick - start >= 40);
        hits.values().removeIf(start -> tick - start >= 80);
    }

    public static void reset() {
        INSTANCE.attacks.clear();
        INSTANCE.hits.clear();
    }

    public static void melee(PlayerEntity player, Entity target) {
        var mc = MinecraftClient.getInstance();
        if (player == mc.player && OneSwapConfig.get().hudActive() && TargetScan.eligible(mc, target)
                && Targeting.opponent(player, target)) INSTANCE.intent(target.getUuid(), player.age);
    }

    public static void release(PlayerEntity player) {
        var mc = MinecraftClient.getInstance();
        if (player != mc.player || !player.isUsingItem() || !OneSwapConfig.get().hudActive()) return;
        var shot = RangedShot.equipped(mc.player);
        if (shot != null && shot.projectile().speed() > 0) rememberShot(mc);
    }

    public static boolean chargedCrossbow(PlayerEntity player, Hand hand) {
        var mc = MinecraftClient.getInstance();
        if (player != mc.player || !player.getStackInHand(hand).isOf(Items.CROSSBOW)) return false;
        var shot = RangedShot.equipped(mc.player);
        return shot != null && shot.weapon() == RangedShot.Weapon.CROSSBOW;
    }

    public static void rememberShot(MinecraftClient mc) {
        UUID id = AimGuide.focused();
        if (id != null && CombatScene.active(mc)) INSTANCE.intent(id, mc.player.age);
    }
}
