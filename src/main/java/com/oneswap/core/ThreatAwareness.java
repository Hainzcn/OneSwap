package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.GuardianEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 方向提示与短期标记只消费客户端证据，不向伤害账本、围攻或副手写入状态。 */
public final class ThreatAwareness {
    static final ThreatAwareness INSTANCE = new ThreatAwareness();
    private static final int NEVER = -10000;
    private static final int MOB_ATTACK_TICKS = 100;
    private static final int BOW_TICKS = 200;
    private static final int BOW_FADE = 10;
    private static final int HOLD = 6;
    private static final int FADE = 8;
    private final Map<UUID, Cue> sources = new HashMap<>();

    public sealed interface Tag {}
    public enum Tint implements Tag { NONE, YELLOW, RED }
    public record BowWarning(int ticksLeft) implements Tag {
        public float strength(float progress) {
            return smooth((ticksLeft - progress) / BOW_FADE);
        }
    }

    private static float smooth(double fraction) {
        double t = Math.clamp(fraction, 0, 1);
        return (float) (t * t * (3 - 2 * t));
    }

    public record Cue(UUID uuid, int id, Vec3d previous, Vec3d origin, boolean player, int aimed, int attacked) {
        public Vec3d position(int tick, float progress) {
            return Math.max(aimed, attacked) == tick ? previous.lerp(origin, progress) : origin;
        }

        Tag tag(int tick) {
            if (player) {
                int left = BOW_TICKS - (tick - aimed);
                return left > 0 ? new BowWarning(left) : Tint.NONE;
            }
            if (tick - attacked < MOB_ATTACK_TICKS) return Tint.RED;
            return tick - aimed <= FADE ? Tint.YELLOW : Tint.NONE;
        }

        public float attackStrength(double tick) { return smooth(1 - (tick - attacked - HOLD) / FADE); }
        public float aimStrength(double tick) { return smooth(1 - (tick - aimed - 1) / FADE); }

        boolean expired(int tick) { return attackStrength(tick) == 0 && tag(tick) == Tint.NONE; }
    }

    static boolean active(MinecraftClient mc) {
        return OneSwapConfig.get().threatAwareness && CombatScene.active(mc);
    }

    public static void reset() {
        INSTANCE.sources.clear();
        AttackSignals.clear();
    }

    static void begin(MinecraftClient mc) {
        if (!active(mc)) {
            reset();
            return;
        }
        int tick = mc.player.age;
        INSTANCE.sources.values().removeIf(c -> {
            if (c.expired(tick)) return true;
            var e = mc.world.getEntityById(c.id);
            return e != null && (!c.uuid.equals(e.getUuid()) || !Targeting.opponent(mc.player, e));
        });
        AttackSignals.resolve(mc);
    }

    void signal(UUID uuid, int id, Vec3d point, boolean player, boolean attack, int tick) {
        var prior = sources.get(uuid);
        if (prior != null && prior.id != id) prior = null;
        int aimed = prior == null ? NEVER : prior.aimed;
        int attacked = prior == null ? NEVER : prior.attacked;
        Vec3d from = point;
        if (prior != null && prior.origin.squaredDistanceTo(point) <= 16) {
            int last = Math.max(aimed, attacked);
            if (last == tick) from = prior.previous;
            if (last == tick - 1) from = prior.origin;
        }
        sources.put(uuid, new Cue(uuid, id, from, point, player, attack ? aimed : tick, attack ? tick : attacked));
    }

    static void record(MinecraftClient mc, Entity source, boolean attack) {
        if (source == null || !Targeting.opponent(mc.player, source)) return;
        INSTANCE.signal(source.getUuid(), source.getId(), source.getBoundingBox().getCenter(),
                source instanceof PlayerEntity, attack, mc.player.age);
    }

    Tag tag(UUID uuid, int id, int tick) {
        var cue = sources.get(uuid);
        return cue == null || cue.id != id ? Tint.NONE : cue.tag(tick);
    }

    List<Cue> snapshot(int tick) {
        return sources.isEmpty() ? List.of() : sources.values().stream()
                .filter(c -> c.aimStrength(tick) > 0 || c.attackStrength(tick) > 0).toList();
    }

    static Vec3d look(LivingEntity actor) {
        return Vec3d.fromPolar(actor.getPitch(), actor.getHeadYaw());
    }

    static void watchMob(MinecraftClient mc, MobEntity mob) {
        boolean directed = mob instanceof GuardianEntity guardian
                ? guardian.hasBeamTarget() && guardian.getBeamTarget() == mc.player
                : mob.isAttacking() && !mob.isUsingItem() && mob.squaredDistanceTo(mc.player) <= 64
                && mob.isInAttackRange(mc.player) && MobShot.action(mob) == null;
        if (!directed || !TargetScan.eligible(mc, mob) || mc.player.isTeammate(mob)) return;
        if (mob instanceof GuardianEntity || sight(mc, mob, 8, 0.15)) record(mc, mob, false);
    }

    /** 准星射线必须先触及本人。弹道的首碰另由 ProjectileForecast 沿实际路径判断。 */
    static boolean sight(MinecraftClient mc, LivingEntity actor, double range, double margin) {
        var eye = actor.getEyePos();
        var end = eye.add(look(actor).multiply(range));
        var hit = Targeting.contact(eye, end, mc.player.getBoundingBox().expand(margin), false);
        if (hit == null || !Targeting.open(mc, eye, hit.point())) return false;
        var bounds = new Box(eye, hit.point()).expand(0.01);
        for (var other : mc.world.getOtherEntities(actor, bounds, e -> e != mc.player && e.canHit()
                && !e.isSpectator() && !actor.isConnectedThroughVehicle(e))) {
            if (Targeting.contact(eye, hit.point(), other.getBoundingBox(), false) != null) return false;
        }
        return true;
    }
}
