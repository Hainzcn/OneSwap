package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.PersistentProjectileAccessor;
import com.oneswap.mixin.ProjectileAccessor;
import com.oneswap.mixin.TridentAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectCategory;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.AbstractWindChargeEntity;
import net.minecraft.entity.projectile.BreezeWindChargeEntity;
import net.minecraft.entity.projectile.ExplosiveProjectileEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.entity.projectile.SmallFireballEntity;
import net.minecraft.entity.projectile.TridentEntity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.entity.projectile.thrown.SplashPotionEntity;
import net.minecraft.item.Items;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 实体轨迹和出手假设共用首碰求解。只有实际来袭弹体向防御逻辑提供风险。 */
public final class ProjectileForecast {
    private static final int HELD_PEARL = -1;
    private static final Options SENSE_ONLY = new Options(false, false, false, false, false, true);

    public enum Kind {
        PEARL, ARROW, TRIDENT, WIND, BREEZE, SMALL_FIREBALL, FIREBALL, POTION;

        boolean wind() { return this == WIND || this == BREEZE; }

        boolean fireball() { return this == SMALL_FIREBALL || this == FIREBALL; }

        boolean explosive() { return wind() || fireball(); }

        // 投掷物和火球在移动前更新速度，箭与三叉戟在移动后更新。
        Vec3d step(Vec3d velocity, double acceleration) {
            return switch (this) {
                case PEARL -> PearlBallistics.nextVelocity(velocity);
                case POTION -> velocity.add(0, -0.05, 0).multiply(0.99F);
                case SMALL_FIREBALL, FIREBALL -> velocity.add(velocity.normalize().multiply(acceleration)).multiply(0.95F);
                default -> velocity;
            };
        }

        boolean persistent() { return this == ARROW || this == TRIDENT; }

        double blastRadius() {
            return switch (this) {
                case WIND -> 2.4;
                case BREEZE -> 6;
                case FIREBALL -> 2;
                case POTION -> 4;
                default -> 0;
            };
        }
    }
    public enum Source { SELF, TEAM, HOSTILE, UNKNOWN }
    public enum Risk { NONE, DIRECT, BLAST }
    public enum Evidence { CONTACT, CLEAR_PASS, UNKNOWN }
    public record Prediction(int id, UUID uuid, Kind kind, Source source, Vec3d origin, Vec3d direction,
                             Vec3d impact, Direction side, Box arrival, double time, double speed, Risk risk, Evidence evidence,
                             List<Vec3d> path, boolean showsImpact, boolean aimedAtSelf) {
        public boolean launched() { return id != HELD_PEARL; }

        public Vec3d position(MinecraftClient mc, float progress) {
            if (!launched()) return uuid.equals(mc.player.getUuid()) && previewPearl(mc.player) ? origin : null;
            var entity = mc.world.getEntityById(id);
            if (entity == null || entity.isRemoved() || !entity.getUuid().equals(uuid)) return null;
            var point = entity.getLerpedPos(progress);
            return point.squaredDistanceTo(origin) <= 16 ? point : origin;
        }

        public boolean showPath(OneSwapConfig cfg) {
            return options(cfg, true).full(kind, source);
        }

        public boolean danger() { return source != Source.SELF && risk != Risk.NONE; }
        boolean threatensSelf() { return danger() || aimedAtSelf; }
        boolean credible() { return danger() && kind != Kind.POTION && time <= 10 && source == Source.HOSTILE; }
    }

    public record Observation(List<Prediction> projectiles, Map<UUID, IncomingAim> aims) {
        static final Observation EMPTY = new Observation(List.of(), Map.of());
    }

    record Options(boolean pearls, boolean outgoing, boolean paths, boolean warnings, boolean guard, boolean sense) {
        boolean active() { return pearls || outgoing || paths || warnings || guard || sense; }

        boolean full(Kind kind, Source source) {
            if (source == Source.TEAM) return false;
            if (kind == Kind.PEARL) return pearls;
            return source == Source.SELF ? outgoing && kind.persistent() : paths;
        }

        boolean tracks(Kind kind, Source source) {
            if (full(kind, source)) return true;
            return kind != Kind.PEARL && (source == Source.HOSTILE && (guard || warnings || sense)
                    || source == Source.UNKNOWN && (warnings || sense));
        }
    }

    record Launch(int id, UUID uuid, Kind kind, Source source, Vec3d origin, Vec3d velocity,
                  int age, Set<UUID> owners, boolean leftOwner, Box body, double acceleration) {}

    interface Terrain extends ProjectilePath.Terrain {
        default boolean clear(Vec3d from, Vec3d to) { return true; }
        default Box standing(Launch launch, Vec3d from) { return null; }
    }

    private ProjectileForecast() {}

    static Options options(OneSwapConfig cfg, boolean hud) {
        return new Options(hud && cfg.pearlLanding, hud && cfg.arrowGuide && cfg.projectileTrail,
                hud && cfg.incomingPaths, hud && cfg.dangerWarning, cfg.smartActive() && (cfg.smartShield || cfg.smartTotem),
                hud && cfg.threatAwareness);
    }

    static Source source(boolean self, boolean teammate, boolean hostile) {
        if (self) return Source.SELF;
        if (teammate) return Source.TEAM;
        return hostile ? Source.HOSTILE : Source.UNKNOWN;
    }

    static boolean harmful(PotionContentsComponent contents) {
        for (var effect : contents.getEffects()) {
            if (effect.getEffectType().value().getCategory() == StatusEffectCategory.HARMFUL) return true;
        }
        return false;
    }

    private static Kind type(ProjectileEntity e) {
        if (e instanceof EnderPearlEntity) return Kind.PEARL;
        if (e instanceof SmallFireballEntity) return Kind.SMALL_FIREBALL;
        if (e instanceof FireballEntity) return Kind.FIREBALL;
        if (e instanceof SplashPotionEntity potion) {
            var contents = potion.getStack().getOrDefault(DataComponentTypes.POTION_CONTENTS, PotionContentsComponent.DEFAULT);
            return harmful(contents) ? Kind.POTION : null;
        }
        if (e instanceof AbstractWindChargeEntity wind) {
            if (wind.accelerationPower != 0) return null;
            return e instanceof BreezeWindChargeEntity ? Kind.BREEZE : Kind.WIND;
        }
        if (!(e instanceof PersistentProjectileEntity arrow) || arrow.isNoClip()
                || ((PersistentProjectileAccessor) arrow).oneswap$isInGround()) return null;
        if (e instanceof TridentEntity) return ((TridentAccessor) e).oneswap$dealtDamage() ? null : Kind.TRIDENT;
        return e.getType() == EntityType.ARROW || e.getType() == EntityType.SPECTRAL_ARROW ? Kind.ARROW : null;
    }

    static Set<UUID> owners(Entity owner) {
        if (owner == null) return Set.of();
        var root = owner.getRootVehicle();
        if (root == owner && !root.hasPassengers()) return Set.of(owner.getUuid());
        return root.streamSelfAndPassengers().filter(Entity::canBeHitByProjectile)
                .map(Entity::getUuid).collect(Collectors.toUnmodifiableSet());
    }

    private static Launch actual(ProjectileEntity e, Kind kind, Source source) {
        double power = e instanceof ExplosiveProjectileEntity explosive ? explosive.accelerationPower : 0;
        return new Launch(e.getId(), e.getUuid(), kind, source, e.getEntityPos(), e.getVelocity(), e.age,
                owners(e.getOwner()), ((ProjectileAccessor) e).oneswap$leftOwner(), e.getBoundingBox(), power);
    }

    private static void released(MinecraftClient mc, LivingEntity owner, Kind kind, ProjectileEntity shot) {
        if (shot.age > 2 || ShotHistory.INSTANCE.recent(shot.getUuid()) != null) return;
        var origin = shot.getEntityPos().subtract(shot.getVelocity().multiply(shot.age));
        var muzzle = owner instanceof MobEntity mob && (kind.fireball() || kind == Kind.BREEZE)
                ? MobShot.predict(mob, kind, mc.player).origin() : owner.getEyePos();
        // 新进入跟踪范围的飞行实体在客户端同样可能从 age=0 开始。
        if (origin.squaredDistanceTo(muzzle) > 4) return;
        var release = ShotHistory.INSTANCE.release(ShotHistory.Key.of(owner, kind), shot.getUuid(), origin,
                shot.getVelocity(), mc.player.age - shot.age);
        if (release != null && release.matched() && OneSwapConfig.get().threatAwareness) {
            ThreatAwareness.INSTANCE.observe(actual(shot, kind, Source.UNKNOWN), null, release, mc.player.age);
            ThreatAwareness.ranged(mc, owner);
        }
    }

    /** 贴身射击可能在首次刻末采集前就被格挡或移除，加载时同步交接出手状态并核验第一段。 */
    public static void onLoad(Entity entity, ClientWorld world) {
        if (!(entity instanceof ProjectileEntity e) || !(e.getOwner() instanceof LivingEntity owner)) return;
        var mc = MinecraftClient.getInstance();
        var cfg = OneSwapConfig.get();
        if (world != mc.world || !(cfg.threatAwareness || cfg.incomingAim) || !CombatScene.active(mc)
                || !Targeting.opponent(mc.player, owner) || e.isInvisibleTo(mc.player)) return;
        Kind kind = type(e);
        if (kind == null || kind == Kind.PEARL || e.getVelocity().lengthSquared() < 1e-8) return;
        released(mc, owner, kind, e);
        if (!cfg.threatAwareness) return;
        var launch = actual(e, kind, Source.UNKNOWN);
        if (!firstStepReaches(launch, mc.player.getBoundingBox())) return;
        var bodies = obstacles(mc, ProjectilePath.bodies(mc, Set.of(), other -> true), launch, owner);
        var result = solve(launch, bodies, mc.player.getUuid(), PlayerPath.of(mc), terrain(mc), SENSE_ONLY);
        ThreatAwareness.INSTANCE.observe(launch, result, ShotHistory.INSTANCE.recent(launch.uuid), mc.player.age);
        if (result.threatensSelf()) ThreatAwareness.ranged(mc, owner);
    }

    static boolean firstStepReaches(Launch launch, Box target) {
        var end = launch.origin.add(launch.kind.step(launch.velocity, launch.acceleration));
        return ProjectilePath.entry(target.expand(ArrowBallistics.margin(launch.age + 1)), launch.origin, end) != null;
    }

    private static boolean previewPearl(PlayerEntity player) {
        return PearlTracker.current() == null && player.isHolding(Items.ENDER_PEARL);
    }

    static Observation observe(MinecraftClient mc, int fullPaths) {
        if (mc.player == null || mc.world == null || !mc.player.isAlive() || mc.player.isSpectator()
                || mc.isPaused() || mc.currentScreen != null) return Observation.EMPTY;
        var cfg = OneSwapConfig.get();
        boolean hud = CombatScene.active(mc);
        var options = options(cfg, hud);
        boolean previews = hud && cfg.incomingAim;
        boolean observeAim = ShotHistory.INSTANCE.begin(mc.player.age, options.sense, previews, key -> {
            var actor = mc.world.getEntityById(key.id());
            return TargetScan.eligible(mc, actor) && actor.getUuid().equals(key.uuid()) && !mc.player.isTeammate(actor);
        });
        if (!options.active() && !observeAim) return Observation.EMPTY;
        List<LivingEntity> actors = observeAim ? new ArrayList<>() : List.of();
        var player = mc.player;
        Vec3d eye = player.getEyePos();
        var launches = new ArrayList<Launch>();
        if (options.pearls && previewPearl(player)) {
            var pearl = PlayerPath.of(mc).shot(0).launch(player.getRotationVector());
            launches.add(new Launch(HELD_PEARL, player.getUuid(), Kind.PEARL, Source.SELF, pearl.position(),
                    pearl.velocity(), 0, owners(player), false, EntityType.ENDER_PEARL.getDimensions().getBoxAt(pearl.position()), 0));
        }
        for (var entity : mc.world.getEntities()) {
            if (observeAim && entity instanceof LivingEntity actor) {
                if (options.sense && actor instanceof MobEntity mob) ThreatAwareness.watchMob(mc, mob);
                if (IncomingAim.sample(mc, actor)) actors.add(actor);
                continue;
            }
            if (!(entity instanceof ProjectileEntity e) || e.isRemoved()
                    || e.squaredDistanceTo(player) > TargetScan.RANGE * TargetScan.RANGE) continue;
            Kind kind = type(e);
            if (kind == null) {
                if (options.sense) ThreatAwareness.INSTANCE.unload(e.getUuid(), e.getId());
                continue;
            }
            Entity owner = e.getOwner();
            if (e.isInvisibleTo(player) && !(owner == player && kind == Kind.PEARL)) continue;
            boolean moving = e.getVelocity().lengthSquared() >= 1e-8;
            // 投掷物的物品组件可能晚于出生包到达，离开第一段后仍可确认弹种与出手时间。
            if (observeAim && moving && kind != Kind.PEARL && e.age <= 2 && owner instanceof LivingEntity shooter
                    && Targeting.opponent(player, shooter)) released(mc, shooter, kind, e);
            if (!options.active()) continue;
            boolean tracked = options.sense && ThreatAwareness.INSTANCE.tracking(e.getUuid(), e.getId());
            if (!moving || e.isTouchingWater() || e.isInLava()) {
                if (tracked && owner != player && (owner == null || !player.isTeammate(owner))) {
                    ThreatAwareness.INSTANCE.observe(actual(e, kind, Source.UNKNOWN), null, null, player.age);
                }
                continue;
            }
            if (!tracked && kind != Kind.PEARL && owner != player && !kind.explosive()
                    && !approaching(e.getEntityPos().subtract(eye), e.getVelocity(), player.getVelocity())) continue;
            Source source = source(owner == player, owner != null && player.isTeammate(owner),
                    owner != null && (ThreatTracker.isThreat(owner, player, cfg.hostilePlayerTracking)
                            || owner instanceof PlayerEntity other && EnemyMarks.preferred(other)
                            || DamageLedger.INSTANCE.attackedBy(owner.getUuid())));
            if (!options.tracks(kind, source)) continue;
            launches.add(actual(e, kind, source));
        }
        int previewLimit = previews ? Math.min(8, fullPaths) : 0;
        var draws = observeAim ? IncomingAim.collect(mc, actors, options.sense) : List.<IncomingAim.Draw>of();
        if (launches.isEmpty() && draws.isEmpty()) return Observation.EMPTY;
        var scene = ProjectilePath.bodies(mc, Set.of(), e -> true);
        var terrain = terrain(mc);
        var path = PlayerPath.of(mc);
        var results = new ArrayList<Prediction>();
        if (launches.size() > fullPaths) {
            launches.sort(Comparator.comparingDouble(a -> a.origin.squaredDistanceTo(eye)));
        }
        var shortPaths = new Options(false, false, false, options.warnings, options.guard, options.sense);
        int ownPaths = fullPaths;
        for (var launch : launches) {
            var detail = options;
            if (launch.kind != Kind.PEARL) {
                if (launch.source == Source.SELF) {
                    if (--ownPaths < 0) continue;
                } else if (options.paths && --fullPaths < 0) {
                    detail = shortPaths;
                }
            }
            Entity projectile = launch.id == HELD_PEARL ? null : mc.world.getEntityById(launch.id);
            Entity owner = projectile instanceof ProjectileEntity e ? e.getOwner() : player;
            var bodies = obstacles(mc, scene, launch, owner);
            var result = solve(launch, bodies, player.getUuid(), path, terrain, detail);
            if (result == null) continue;
            if (options.sense && launch.source != Source.SELF && launch.kind != Kind.PEARL) {
                if (!result.danger() && passed(launch.origin, launch.velocity, path.at(0), launch.kind)) {
                    ThreatAwareness.INSTANCE.unload(launch.uuid, launch.id);
                } else {
                    ThreatAwareness.INSTANCE.observe(launch, result, ShotHistory.INSTANCE.recent(launch.uuid), player.age);
                }
                if (result.threatensSelf()) ThreatAwareness.ranged(mc, owner);
            }
            if (!result.path().isEmpty() || result.credible()) results.add(result);
        }
        results.sort(Comparator.comparing((Prediction p) -> !p.danger()).thenComparingDouble(Prediction::time)
                .thenComparing(p -> p.risk() != Risk.DIRECT).thenComparing(Prediction::uuid));
        if (draws.isEmpty()) return new Observation(List.copyOf(results), Map.of());
        var aims = new HashMap<UUID, IncomingAim>();
        var previewOnly = new Options(false, false, true, false, false, true);
        for (var draw : draws) {
            if (!options.sense && aims.size() >= previewLimit) break;
            boolean show = aims.size() < previewLimit && MarkerPolicy.allowed(mc, draw.shooter(), false);
            if (!show && !options.sense) continue;
            var launch = draw.launch();
            var bodies = obstacles(mc, scene, launch, draw.shooter());
            var result = solve(launch, bodies, player.getUuid(), path, terrain, show ? previewOnly : SENSE_ONLY);
            if (result == null) continue;
            if (options.sense && result.threatensSelf()) {
                ShotHistory.INSTANCE.prepare(ShotHistory.Key.of(draw.shooter(), launch.kind),
                        launch.origin, launch.velocity, player.age);
            }
            if (show) {
                var aim = IncomingAim.from(draw.held(), result);
                if (aim != null) aims.put(aim.uuid(), aim);
            }
        }
        return new Observation(List.copyOf(results), Map.copyOf(aims));
    }

    private static List<ProjectilePath.Body> obstacles(MinecraftClient mc, List<ProjectilePath.Body> scene,
                                                        Launch launch, Entity owner) {
        var bodies = new ArrayList<ProjectilePath.Body>();
        for (var body : scene) {
            var e = mc.world.getEntity(body.id());
            if (e == null || e instanceof ProjectileEntity && body.id().equals(launch.uuid)) continue;
            if (launch.kind.explosive() && e.noClip) continue;
            if (launch.kind.wind() && (e instanceof AbstractWindChargeEntity || e.getType() == EntityType.END_CRYSTAL)) continue;
            if (launch.kind.persistent() && owner instanceof PlayerEntity archer
                    && e instanceof PlayerEntity other && !archer.shouldDamagePlayer(other)) continue;
            bodies.add(body);
        }
        return bodies;
    }

    private static Terrain terrain(MinecraftClient mc) {
        return new Terrain() {
            public ProjectilePath.Hit block(Vec3d from, Vec3d to, int tick) {
                return ProjectilePath.obstruction(mc, from, to, tick);
            }

            public boolean clear(Vec3d from, Vec3d to) {
                return Targeting.open(mc, from, to);
            }

            public Box standing(Launch launch, Vec3d from) {
                var owner = mc.world.getEntityById(launch.id) instanceof EnderPearlEntity e ? e.getOwner() : null;
                if (!(owner instanceof PlayerEntity target) || !target.isAlive()) return null;
                var body = target.getDimensions(EntityPose.STANDING).getBoxAt(from);
                if (!PlayerPath.loaded(mc, body) || !mc.world.isSpaceEmpty(target, body)
                        || mc.world.containsFluid(body)) return null;
                return body;
            }
        };
    }

    static boolean approaching(Vec3d delta, Vec3d v, Vec3d player) {
        Vec3d relative = v.subtract(player);
        double time = Math.clamp(-(delta.x * relative.x + delta.z * relative.z)
                / Math.max(1e-9, relative.horizontalLengthSquared()), 0, 36);
        double margin = 6 + 0.45 * time + player.horizontalLength() * time;
        return delta.add(relative.multiply(time)).horizontalLengthSquared() <= margin * margin;
    }

    /** 在水平飞行方向上越过整个碰撞箱及最大波及范围才算通过。垂直落弹须已低于脚部。 */
    static boolean passed(Vec3d point, Vec3d velocity, PlayerPath.Frame self, Kind kind) {
        if (!self.reliable()) return false;
        double clearance = kind.blastRadius() + ArrowBallistics.margin(ArrowBallistics.MAX_TICKS);
        var relative = velocity.subtract(self.velocity());
        if (velocity.y < 0 && relative.y < 0 && point.y < self.body().minY - clearance) return true;
        if (velocity.horizontalLengthSquared() < 1e-9) return false;
        var d = point.subtract(self.body().getCenter());
        double along = d.x * velocity.x + d.z * velocity.z;
        double extent = (Math.abs(velocity.x) * self.body().getLengthX() + Math.abs(velocity.z) * self.body().getLengthZ()) / 2;
        return along > extent + clearance * velocity.horizontalLength()
                && relative.x * velocity.x + relative.z * velocity.z > 0;
    }

    private static boolean departed(Launch launch, List<ProjectilePath.Body> bodies, UUID player, PlayerPath path,
                                    Vec3d from, Vec3d velocity, int tick) {
        if (launch.owners.isEmpty()) return true;
        Box area = launch.body.offset(from.subtract(launch.origin)).stretch(velocity).expand(1);
        if (launch.owners.contains(player) && path.at(tick).body().intersects(area)) return false;
        for (var body : bodies) {
            if (launch.owners.contains(body.id()) && body.at(tick).intersects(area)) return false;
        }
        return true;
    }

    private static Risk risk(Launch launch, ProjectilePath.Hit hit, UUID player, PlayerPath path,
                             Terrain terrain, int tick) {
        if (launch.kind == Kind.PEARL) return Risk.NONE;
        if (player.equals(hit.entity())) return Risk.DIRECT;
        double radius = launch.kind.blastRadius();
        if (radius == 0 || launch.source == Source.SELF) return Risk.NONE;
        var center = !launch.kind.wind() || hit.side() == null ? hit.position()
                : hit.position().add(Vec3d.of(hit.side().getVector()).multiply(0.25));
        var self = path.at(tick);
        var next = path.at(tick + 1);
        if (!next.reliable()) return Risk.NONE;
        var offset = next.feet().subtract(self.feet()).multiply(hit.time() - tick);
        if (launch.kind == Kind.POTION) {
            var bottle = launch.body.offset(center.subtract(launch.origin));
            var target = self.body().offset(offset);
            double margin = ArrowBallistics.margin(launch.age + tick + 1);
            return bottle.expand(radius, 2, radius).intersects(target)
                    && bottle.squaredMagnitude(target.expand(margin)) < radius * radius ? Risk.BLAST : Risk.NONE;
        }
        return self.feet().add(offset).squaredDistanceTo(center) < radius * radius
                && terrain.clear(self.eye().add(offset), center) ? Risk.BLAST : Risk.NONE;
    }

    static Prediction solve(Launch launch, List<ProjectilePath.Body> bodies, UUID player, PlayerPath path,
                            Terrain terrain, Options options) {
        boolean pearl = launch.kind == Kind.PEARL;
        boolean whole = options.full(launch.kind, launch.source);
        Vec3d from = launch.origin;
        Vec3d v = launch.velocity;
        List<Vec3d> nodes = whole || options.warnings ? new ArrayList<>(whole ? 16 : 4) : List.of();
        if (whole) nodes.add(from);
        Vec3d[] tail = !whole && options.warnings ? new Vec3d[4] : null;
        boolean left = launch.leftOwner;
        boolean aimed = false;
        boolean checkAim = options.sense && launch.age <= 2 && !pearl && launch.source != Source.SELF;
        int limit = pearl || launch.source == Source.SELF ? ArrowBallistics.MAX_TICKS
                : !whole && !options.warnings && !options.sense ? 10 : launch.kind.fireball() ? 64 : 36;
        int t = 0;
        for (; t < limit; t++) {
            v = launch.kind.step(v, launch.acceleration);
            Vec3d to = from.add(v);
            var block = terrain.block(from, to, t);
            // 箭与三叉戟在检测首碰前更新所有者豁免，投掷物和火球在完成移动之后更新。
            if (!left && launch.kind.persistent()) left = departed(launch, bodies, player, path, from, v, t);
            // World.tickEntity 在分派本次移动前递增 age。
            double margin = ArrowBallistics.margin(launch.age + t + 1);
            var first = ProjectilePath.first(block, bodies, from, to, t, 1, margin, left ? Set.of() : launch.owners);
            if (left || !launch.owners.contains(player)) {
                // 刚出手的弹体可以瞄准此刻的位置而被随后横移躲开。该证据不参与实际命中或防御。
                if (checkAim && !aimed) {
                    aimed = ProjectilePath.nearer(first, from, to, t, player,
                            path.at(0).body().expand(margin), Vec3d.ZERO) != first;
                }
                var self = path.at(t);
                var next = path.at(t + 1);
                // 本人未来位置失效时仍可推演已加载区域内的弹体，不能据此认定本人将受击。
                if (next.reliable()) {
                    first = ProjectilePath.nearer(first, from, to, t, player,
                            self.body().expand(margin), next.feet().subtract(self.feet()));
                } else if (!whole && !options.sense) {
                    break;
                }
            }
            if (first != null && first.type() == ProjectilePath.Type.UNKNOWN) break;
            Vec3d end = first == null ? to : first.position();
            // 轨迹受世界深度测试遮挡。单个采样点不可见不代表后续线段也不可见。
            if (whole) nodes.add(end);
            if (tail != null) tail[t % 4] = from;
            if (first != null) {
                Risk risk = risk(launch, first, player, path, terrain, t);
                if (!whole && !options.sense && risk == Risk.NONE) return null;
                var evidence = path.at(t + 1).reliable() ? Evidence.CONTACT : Evidence.UNKNOWN;
                if (tail != null && risk != Risk.NONE) {
                    for (int i = Math.max(0, t - 2); i <= t; i++) nodes.add(tail[i % 4]);
                    nodes.add(end);
                }
                boolean marker = whole && risk != Risk.DIRECT && terrain.clear(path.at(0).eye(), end.lerp(from, 0.01));
                // 原版珍珠传送读取 getLastRenderPos()，对应首碰线段的起点。
                var arrival = pearl && launch.source != Source.SELF && marker && first.side() == Direction.UP
                        ? terrain.standing(launch, from) : null;
                return new Prediction(launch.id, launch.uuid, launch.kind, launch.source, launch.origin, v.normalize().negate(),
                        end, first.side(), arrival, first.time(), v.length(), risk, evidence, List.copyOf(nodes), marker, aimed);
            }
            if (!left && !launch.kind.persistent()) left = departed(launch, bodies, player, path, to, v, t + 1);
            from = to;
            if (launch.kind.persistent()) v = ArrowBallistics.nextVelocity(v);
        }
        if (!whole && !options.sense) return null;
        var evidence = t == limit && !pearl && launch.source != Source.SELF && passed(from, v, path.at(t), launch.kind)
                ? Evidence.CLEAR_PASS : Evidence.UNKNOWN;
        return new Prediction(launch.id, launch.uuid, launch.kind, launch.source, launch.origin, v.normalize().negate(),
                null, null, null, t, v.length(), Risk.NONE, evidence, List.copyOf(nodes), false, aimed);
    }
}
