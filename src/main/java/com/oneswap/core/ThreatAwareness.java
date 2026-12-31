package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.GuardianEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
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

    public record Charge(int round, float from, float to) {
        public static final Charge UNKNOWN = new Charge(0, -1, -1);

        static Charge at(int round, float fraction) {
            if (!Float.isFinite(fraction)) return UNKNOWN;
            float value = Math.clamp(fraction, 0, 1);
            return new Charge(round, value, value);
        }

        Charge after(Charge prior) {
            return prior != null && prior.round == round && prior.to >= 0 && prior.to <= to
                    ? new Charge(round, prior.to, to) : this;
        }

        public float amount(float progress) {
            return from + (to - from) * Math.clamp(progress, 0, 1);
        }
    }

    public record State(boolean red, int bowTicks, Charge preparation) {
        public static final State NONE = new State(false, 0, null);
        public static final State RED = new State(true, 0, null);

        State withRed(boolean hostile) {
            return hostile && !red ? new State(true, bowTicks, preparation) : this;
        }

        public boolean aiming() { return bowTicks == BOW_TICKS || preparation != null; }
        public boolean warned() { return bowTicks > 0 || preparation != null; }

        public float strength(float progress) {
            return smooth((bowTicks - progress) / BOW_FADE);
        }
    }

    private static float smooth(double fraction) {
        double t = Math.clamp(fraction, 0, 1);
        return (float) (t * t * (3 - 2 * t));
    }

    public record Cue(UUID uuid, int id, Vec3d previous, Vec3d origin, boolean player, int aimed, int attacked, Charge charge) {
        public Vec3d position(int tick, float progress) {
            return Math.max(aimed, attacked) == tick ? previous.lerp(origin, progress) : origin;
        }

        State state(int tick) {
            if (player) {
                int left = BOW_TICKS - (tick - aimed);
                return left > 0 ? new State(false, left, null) : State.NONE;
            }
            boolean red = tick - attacked < MOB_ATTACK_TICKS;
            if (aimed == tick) return new State(red, 0, charge);
            return red ? State.RED : State.NONE;
        }

        public float attackStrength(double tick) { return smooth(1 - (tick - attacked - HOLD) / FADE); }
        public float aimStrength(double tick) { return smooth(1 - (tick - aimed - 1) / FADE); }

        boolean expired(int tick) {
            return player ? tick - aimed >= BOW_TICKS && attackStrength(tick) == 0
                    : tick - attacked >= MOB_ATTACK_TICKS && aimStrength(tick) == 0;
        }
    }

    static boolean active(MinecraftClient mc) {
        return OneSwapConfig.get().threatAwareness && CombatScene.active(mc);
    }

    public static void reset() {
        INSTANCE.sources.clear();
        AttackSignals.clear();
    }

    // 同一刻可能卸载又重新跟踪同一个 UUID，刻末按 ID 复核无法识别这段中断。
    public static void onUnload(Entity entity, ClientWorld world) {
        if (!(entity instanceof LivingEntity) || world != MinecraftClient.getInstance().world) return;
        var id = entity.getUuid();
        INSTANCE.sources.remove(id);
        ShotHistory.INSTANCE.forget(id);
        AttackSignals.forget(id);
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
            return e == null || !c.uuid.equals(e.getUuid()) || !Targeting.opponent(mc.player, e)
                    || e.isInvisibleTo(mc.player);
        });
        AttackSignals.resolve(mc);
    }

    /** 空准备值表示实际攻击，保留同一射手独立的最后瞄准时间。 */
    void signal(UUID uuid, int id, Vec3d point, boolean player, Charge preparation, int tick) {
        var prior = sources.get(uuid);
        if (prior != null && (prior.id != id || prior.player != player)) prior = null;
        int aimed = prior == null ? NEVER : prior.aimed;
        int attacked = prior == null ? NEVER : prior.attacked;
        Vec3d from = point;
        if (prior != null && prior.origin.squaredDistanceTo(point) <= 16) {
            int last = Math.max(aimed, attacked);
            if (last == tick) from = prior.previous;
            if (last == tick - 1) from = prior.origin;
        }
        boolean attack = preparation == null;
        Charge previous = prior == null ? null : prior.charge;
        Charge charge = attack ? previous : preparation.after(aimed == tick - 1 ? previous : null);
        sources.put(uuid, new Cue(uuid, id, from, point, player, attack ? aimed : tick, attack ? tick : attacked, charge));
    }

    static void attack(MinecraftClient mc, Entity source) {
        if (source == null || !Targeting.opponent(mc.player, source)) return;
        INSTANCE.signal(source.getUuid(), source.getId(), source.getBoundingBox().getCenter(),
                source instanceof PlayerEntity, null, mc.player.age);
    }

    static void aim(MinecraftClient mc, LivingEntity source, Charge preparation) {
        INSTANCE.signal(source.getUuid(), source.getId(), source.getBoundingBox().getCenter(),
                source instanceof PlayerEntity, preparation, mc.player.age);
    }

    State state(UUID uuid, int id, int tick) {
        var cue = sources.get(uuid);
        return cue == null || cue.id != id ? State.NONE : cue.state(tick);
    }

    List<Cue> snapshot(int tick) {
        return sources.isEmpty() ? List.of() : sources.values().stream()
                .filter(c -> c.aimStrength(tick) > 0 || c.attackStrength(tick) > 0).toList();
    }

    static Vec3d look(LivingEntity actor) {
        return Vec3d.fromPolar(actor.getPitch(), actor.getHeadYaw());
    }

    static void watchMob(MinecraftClient mc, MobEntity mob) {
        if (mob instanceof GuardianEntity guardian) {
            if (guardian.hasBeamTarget() && guardian.getBeamTarget() == mc.player
                    && TargetScan.eligible(mc, mob) && !mc.player.isTeammate(mob)) {
                aim(mc, mob, Charge.at(0, guardian.getBeamProgress(0)));
            }
        } else if (mob.isAttacking() && !mob.isUsingItem() && mob.squaredDistanceTo(mc.player) <= 64
                && mob.isInAttackRange(mc.player) && !mob.isHolding(Items.BOW) && !mob.isHolding(Items.CROSSBOW)
                && !mob.isHolding(Items.TRIDENT) && MobShot.action(mob) == null
                && TargetScan.eligible(mc, mob) && !mc.player.isTeammate(mob) && sight(mc, mob, 8, 0.15)) {
            aim(mc, mob, Charge.UNKNOWN);
        }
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
