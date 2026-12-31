package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.ProjectileForecast.Launch;
import com.oneswap.core.ProjectileForecast.Prediction;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.entity.mob.GuardianEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.Items;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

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
    private final Map<UUID, CreeperFuse> fuses = new HashMap<>();
    private final Map<UUID, Impact> impacts = new HashMap<>();
    private final Map<UUID, Flight> flights = new HashMap<>();
    private int since = Integer.MAX_VALUE;
    private final Map<Integer, Flight> departed = new HashMap<>();

    public enum Phase {
        DIRECT, BLAST, MISS, UNKNOWN, RESOLVED;

        public boolean danger() { return this == DIRECT || this == BLAST; }
    }

    /** 光束和爆炸已经发生，来源可以在同一刻卸载。 */
    public record Impact(ThreatSource source, Vec3d origin, int tick) {
        public float strength(double now) {
            return attackFade(now - tick);
        }
    }

    public record Burst(UUID volley, UUID shooter, int shooterId, int tick, Vec3d anchor) {}

    public record Flight(UUID uuid, int id, Kind kind, Burst burst, ThreatSource source, Vec3d direction,
                         Phase phase, double time, int sampled) {
        public boolean matches(Entity e) {
            return e instanceof ProjectileEntity && !e.isRemoved() && id == e.getId() && uuid.equals(e.getUuid());
        }

        Flight resolved(int tick) {
            return phase == Phase.RESOLVED ? this : new Flight(uuid, id, kind, burst, source, direction, Phase.RESOLVED, 0, tick);
        }
    }

    public enum Basis { OBSERVED, INTERVAL, UNKNOWN }

    public record Charge(int round, Basis basis, float from, float to) {
        public static final Charge UNKNOWN = new Charge(0, Basis.UNKNOWN, 0, 0);

        static Charge at(int round, float fraction) {
            return sample(round, Basis.OBSERVED, fraction);
        }

        static Charge interval(int round, float fraction) {
            return sample(round, Basis.INTERVAL, fraction);
        }

        private static Charge sample(int round, Basis basis, float fraction) {
            if (!Float.isFinite(fraction)) return UNKNOWN;
            float value = Math.clamp(fraction, 0, 1);
            return new Charge(round, basis, value, value);
        }

        Charge after(Charge prior) {
            return prior != null && prior.round == round && prior.basis == basis && prior.to <= to
                    ? new Charge(round, basis, prior.to, to) : this;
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

    private static float attackFade(double elapsed) {
        return smooth(1 - (elapsed - HOLD) / FADE);
    }

    public record Cue(ThreatSource source, Vec3d previous, Vec3d origin, int aimed, int attacked,
                      int strike, int released, Charge charge) {
        public Vec3d position(int tick, float progress) {
            return Math.max(aimed, strike) == tick ? previous.lerp(origin, progress) : origin;
        }

        public Charge preparation(int tick) {
            return !source.player() && aimed == tick && aimed > released ? charge : null;
        }

        Cue consume(int tick) {
            return new Cue(source, previous, origin, aimed, attacked, strike, tick, charge);
        }

        State state(int tick) {
            if (source.player()) {
                int left = BOW_TICKS - (tick - aimed);
                return left > 0 ? new State(false, left, null) : State.NONE;
            }
            boolean red = tick - attacked < MOB_ATTACK_TICKS;
            var active = preparation(tick);
            if (active != null) return new State(red, 0, active);
            return red ? State.RED : State.NONE;
        }

        public float attackStrength(double tick) { return attackFade(tick - strike); }
        public float aimStrength(double tick) {
            return aimed <= released ? 0 : smooth(1 - (tick - aimed - 1) / FADE);
        }

        boolean expired(int tick) {
            return source.player() ? tick - aimed >= BOW_TICKS && attackStrength(tick) == 0
                    : tick - attacked >= MOB_ATTACK_TICKS && aimStrength(tick) == 0;
        }
    }

    static boolean active(MinecraftClient mc) {
        return OneSwapConfig.get().threatAwareness && CombatScene.active(mc);
    }

    public static void reset() {
        INSTANCE.sources.clear();
        INSTANCE.impacts.clear();
        INSTANCE.fuses.clear();
        INSTANCE.flights.clear();
        INSTANCE.departed.clear();
        INSTANCE.since = Integer.MAX_VALUE;
        AttackSignals.clear();
    }

    // 同一刻可能卸载又重新跟踪同一个 UUID，刻末按 ID 复核无法识别这段中断。
    public static void onUnload(Entity entity, ClientWorld world) {
        if (world != MinecraftClient.getInstance().world) return;
        if (entity instanceof ProjectileEntity) {
            INSTANCE.unload(entity.getUuid(), entity.getId());
            return;
        }
        if (!(entity instanceof LivingEntity)) return;
        var id = entity.getUuid();
        INSTANCE.sources.remove(id);
        INSTANCE.fuses.remove(id);
        ShotHistory.INSTANCE.forget(id);
        AttackSignals.forget(id);
    }

    static void begin(MinecraftClient mc) {
        if (!active(mc)) {
            reset();
            return;
        }
        int tick = mc.player.age;
        INSTANCE.since = Math.min(INSTANCE.since, tick);
        INSTANCE.fuses.clear();
        INSTANCE.impacts.values().removeIf(impact -> {
            var e = mc.world.getEntityById(impact.source.id());
            return impact.strength(tick) == 0 || e != null && !impact.source.uuid().equals(e.getUuid());
        });
        INSTANCE.departed.values().removeIf(f -> tick - f.sampled > 2);
        INSTANCE.flights.values().removeIf(f -> f.phase == Phase.RESOLVED
                ? tick - f.sampled > 4 && !f.matches(mc.world.getEntityById(f.id))
                : tick - f.sampled > 1 || !f.matches(mc.world.getEntityById(f.id)));
        INSTANCE.sources.values().removeIf(c -> {
            if (c.expired(tick)) return true;
            var e = mc.world.getEntityById(c.source.id());
            return e == null || !c.source.uuid().equals(e.getUuid()) || !Targeting.opponent(mc.player, e)
                    || e.isInvisibleTo(mc.player);
        });
        AttackSignals.resolve(mc);
    }

    /** 空准备值表示实际攻击，保留同一射手独立的最后瞄准时间。 */
    void signal(ThreatSource source, Vec3d point, Charge preparation, int tick) {
        UUID uuid = source.uuid();
        var impact = impacts.get(uuid);
        if (preparation != null && impact != null && impact.source.id() == source.id() && tick - impact.tick <= 2) return;
        var prior = sources.get(uuid);
        if (prior != null && (prior.source.id() != source.id() || !prior.source.type().equals(source.type()))) prior = null;
        int aimed = prior == null ? NEVER : prior.aimed;
        int attacked = prior == null ? NEVER : prior.attacked;
        Vec3d from = point;
        if (prior != null && prior.origin.squaredDistanceTo(point) <= 16) {
            int last = Math.max(aimed, prior.strike);
            if (last == tick) from = prior.previous;
            if (last == tick - 1) from = prior.origin;
        }
        boolean attack = preparation == null;
        Charge previous = prior == null ? null : prior.charge;
        Charge charge = attack ? previous : preparation.after(aimed == tick - 1 ? previous : null);
        int released = prior == null ? NEVER : prior.released;
        sources.put(uuid, new Cue(source, from, point, attack ? aimed : tick, attack ? tick : attacked,
                attack ? tick : prior == null ? NEVER : prior.strike, released, charge));
    }

    static void attack(MinecraftClient mc, Entity source) {
        if (source == null || !Targeting.opponent(mc.player, source)) return;
        INSTANCE.signal(ThreatSource.of(source), source.getBoundingBox().getCenter(), null, mc.player.age);
    }

    static void ranged(MinecraftClient mc, Entity source) {
        if (!(source instanceof LivingEntity) || source instanceof PlayerEntity || !Targeting.opponent(mc.player, source)) return;
        INSTANCE.markAttack(ThreatSource.of(source), source.getBoundingBox().getCenter(), mc.player.age);
    }

    // 飞行中的弹体可以刷新生物红名。射手的新瞄准位置与近战短弧时钟保持独立。
    void markAttack(ThreatSource source, Vec3d point, int tick) {
        var uuid = source.uuid();
        var cue = sources.get(uuid);
        if (cue == null || cue.source.id() != source.id()) {
            sources.put(uuid, new Cue(source, point, point, NEVER, tick, NEVER, NEVER, null));
        } else if (tick != cue.attacked) {
            sources.put(uuid, new Cue(cue.source, cue.previous, cue.origin, cue.aimed, tick,
                    cue.strike, cue.released, cue.charge));
        }
    }

    static void explosion(MinecraftClient mc, Vec3d center, float power) {
        var match = CreeperFuse.match(INSTANCE.fuses.values(), center, power, mc.player.getEntityPos());
        if (match == null) return;
        if (mc.world.getEntityById(match.id()) instanceof CreeperEntity creeper
                && match.uuid().equals(creeper.getUuid()) && !mc.player.isTeammate(creeper)
                && CreeperFuse.priming(creeper.getFuseSpeed(), creeper.isIgnited())) {
            INSTANCE.discharge(ThreatSource.of(creeper), center, mc.player.age);
        }
    }

    boolean recentAim(UUID uuid, int id, int tick) {
        var cue = sources.get(uuid);
        return cue != null && cue.source.id() == id && cue.charge != null && tick - cue.aimed <= 2;
    }

    void discharge(ThreatSource source, Vec3d origin, int tick) {
        var uuid = source.uuid();
        var last = impacts.get(uuid);
        if (last != null && last.source.id() == source.id() && tick - last.tick <= 2) return;
        var cue = sources.get(uuid);
        if (cue != null && cue.source.id() == source.id()) sources.put(uuid, cue.consume(tick));
        impacts.put(uuid, new Impact(source, origin, tick));
    }

    List<Impact> impacts(int tick) {
        return impacts.isEmpty() ? List.of() : impacts.values().stream().filter(i -> i.strength(tick) > 0).toList();
    }

    private Burst fire(ShotHistory.Release release) {
        var key = release.owner();
        var cue = sources.get(key.uuid());
        Vec3d anchor = null;
        if (release.matched() && cue != null && cue.source.id() == key.id()
                && cue.aimed <= release.tick() && cue.aimed >= release.tick() - 2) {
            anchor = cue.origin;
            sources.put(cue.source.uuid(), cue.consume(release.tick()));
        }
        return new Burst(release.volley(), key.uuid(), key.id(), release.tick(), anchor);
    }

    boolean tracking(UUID uuid, int id) {
        var prior = flights.get(uuid);
        return prior != null && prior.id == id && prior.phase != Phase.RESOLVED;
    }

    static void projectile(MinecraftClient mc, Entity owner, Launch shot, Prediction result) {
        INSTANCE.observe(shot, result, ShotHistory.INSTANCE.recent(shot.uuid()), mc.player.age,
                () -> ThreatSource.shooter(mc.player, owner));
    }

    /** 仅对已有关联或威胁证据的实弹保留非危险状态。出手身份固定，风险逐刻替换。 */
    void observe(Launch shot, Prediction result, ShotHistory.Release release, int tick, Supplier<ThreatSource> owner) {
        if (shot.kind() == Kind.PEARL || shot.source() == ProjectileForecast.Source.SELF
                || shot.source() == ProjectileForecast.Source.TEAM) return;
        var prior = flights.get(shot.uuid());
        if (prior != null && (prior.id != shot.id() || prior.kind != shot.kind())) {
            flights.remove(shot.uuid());
            prior = null;
        }
        if (prior != null && prior.phase == Phase.RESOLVED) return;
        departed.remove(shot.id());
        if (result != null && (result.id() != shot.id() || !result.uuid().equals(shot.uuid())
                || result.kind() != shot.kind())) result = null;
        since = Math.min(since, tick);
        if (release != null && (release.owner().kind() != shot.kind() || release.tick() < since
                || release.tick() > tick || tick - release.tick() > 2)) release = null;
        if (prior == null && (release == null || !release.matched()) && (result == null || !result.threatensSelf())) return;
        Burst burst = prior != null ? prior.burst : release == null ? null : fire(release);
        var shooter = prior != null && prior.source != null ? prior.source : owner.get();
        if (shooter != null && burst != null && (shooter.id() != burst.shooterId || !shooter.uuid().equals(burst.shooter))) {
            shooter = null;
        }
        var phase = result == null ? Phase.UNKNOWN : switch (result.risk()) {
            case DIRECT -> Phase.DIRECT;
            case BLAST -> Phase.BLAST;
            case NONE -> result.evidence() == ProjectileForecast.Evidence.UNKNOWN ? Phase.UNKNOWN : Phase.MISS;
        };
        Vec3d direction = result == null ? shot.velocity().normalize().negate() : result.direction();
        if (direction.lengthSquared() < 1e-8 && prior != null) direction = prior.direction;
        flights.put(shot.uuid(), new Flight(shot.uuid(), shot.id(), shot.kind(), burst, shooter, direction,
                phase, phase.danger() ? result.time() : Double.POSITIVE_INFINITY, tick));
    }

    void unload(UUID uuid, int id) {
        if (tracking(uuid, id)) departed.put(id, flights.remove(uuid));
    }

    boolean recentlyRemoved(int id, Entity source, int tick) {
        var flight = departed.get(id);
        if (flight == null || tick - flight.sampled > 2) return false;
        var burst = flight.burst;
        return burst == null || burst.shooterId == source.getId() && burst.shooter.equals(source.getUuid());
    }

    boolean contact(int id, UUID uuid, int tick) {
        var shot = flights.get(uuid);
        if (shot == null || shot.id != id) return false;
        flights.put(uuid, shot.resolved(tick));
        return true;
    }

    // 格挡音效没有弹体编号。只有单一近端直击且没有近战候选时才可归因。
    boolean block(int tick) {
        Flight candidate = null;
        for (var shot : flights.values()) {
            if (shot.phase != Phase.DIRECT || shot.time > tick - shot.sampled + 1 || tick - shot.sampled > 2) continue;
            if (candidate != null) return false;
            candidate = shot;
        }
        return candidate != null && contact(candidate.id, candidate.uuid, tick);
    }

    List<Flight> flights(int tick) {
        return flights.isEmpty() ? List.of() : flights.values().stream()
                .filter(f -> f.sampled == tick || f.phase == Phase.RESOLVED && tick - f.sampled <= 4).toList();
    }

    static void aim(MinecraftClient mc, LivingEntity source, Charge preparation) {
        INSTANCE.signal(ThreatSource.of(source), source.getBoundingBox().getCenter(), preparation, mc.player.age);
    }

    State state(UUID uuid, int id, int tick) {
        var cue = sources.get(uuid);
        return cue == null || cue.source.id() != id ? State.NONE : cue.state(tick);
    }

    List<Cue> snapshot(int tick) {
        return sources.isEmpty() ? List.of() : sources.values().stream()
                .filter(c -> c.aimStrength(tick) > 0 || c.attackStrength(tick) > 0).toList();
    }

    static Vec3d look(LivingEntity actor) {
        return Vec3d.fromPolar(actor.getPitch(), actor.getHeadYaw());
    }

    static void watchMob(MinecraftClient mc, MobEntity mob) {
        if (mob instanceof CreeperEntity creeper) {
            var fuse = CreeperFuse.observe(mc, creeper);
            if (fuse != null) {
                INSTANCE.fuses.put(fuse.uuid(), fuse);
                aim(mc, creeper, fuse.charge());
            }
        } else if (mob instanceof GuardianEntity guardian) {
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
