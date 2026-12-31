package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.PersistentProjectileAccessor;
import com.oneswap.mixin.ProjectileAccessor;
import com.oneswap.mixin.TridentAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.AbstractWindChargeEntity;
import net.minecraft.entity.projectile.BreezeWindChargeEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.entity.projectile.TridentEntity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.item.Items;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 实体轨迹和出手假设共用首碰求解。只有实际来袭弹体向防御逻辑提供风险。 */
public final class ProjectileForecast {
    private static final int HELD_PEARL = -1;

    public enum Kind {
        PEARL, ARROW, TRIDENT, WIND, BREEZE;

        boolean persistent() { return this == ARROW || this == TRIDENT; }

        double blastRadius() {
            return switch (this) {
                case WIND -> 2.4;
                case BREEZE -> 6;
                default -> 0;
            };
        }
    }
    public enum Source { SELF, TEAM, HOSTILE, UNKNOWN }
    public enum Risk { NONE, DIRECT, BLAST }
    public record Prediction(int id, UUID uuid, Kind kind, Source source, Vec3d origin, Vec3d direction,
                             Vec3d impact, Direction side, Box arrival, double time, double speed, Risk risk,
                             List<Vec3d> path) {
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

        public boolean showsImpact() {
            return impact != null && !path.isEmpty() && path.getLast().equals(impact);
        }
        public boolean danger() { return risk != Risk.NONE; }
        boolean credible() { return danger() && time <= 10 && source == Source.HOSTILE; }
    }

    public record Observation(List<Prediction> projectiles, Map<UUID, IncomingAim> aims) {
        static final Observation EMPTY = new Observation(List.of(), Map.of());
    }

    record Options(boolean pearls, boolean outgoing, boolean paths, boolean warnings, boolean guard) {
        boolean active() { return pearls || outgoing || paths || warnings || guard; }

        boolean full(Kind kind, Source source) {
            if (source == Source.TEAM) return false;
            if (kind == Kind.PEARL) return pearls;
            return source == Source.SELF ? outgoing && kind.persistent() : paths;
        }

        boolean tracks(Kind kind, Source source) {
            if (full(kind, source)) return true;
            return kind != Kind.PEARL && (source == Source.HOSTILE && (guard || warnings)
                    || source == Source.UNKNOWN && warnings);
        }
    }

    record Launch(int id, UUID uuid, Kind kind, Source source, Vec3d origin, Vec3d velocity,
                  int age, Set<UUID> owners, boolean leftOwner, Box body) {}

    interface Terrain extends ProjectilePath.Terrain {
        default boolean clear(Vec3d from, Vec3d to) { return true; }
        default Box standing(Launch launch, Vec3d from) { return null; }
    }

    private ProjectileForecast() {}

    static Options options(OneSwapConfig cfg, boolean hud) {
        return new Options(hud && cfg.pearlLanding, hud && cfg.arrowGuide && cfg.projectileTrail,
                hud && cfg.incomingPaths, hud && cfg.dangerWarning, cfg.smartActive() && (cfg.smartShield || cfg.smartTotem));
    }

    static Source source(boolean self, boolean teammate, boolean hostile) {
        if (self) return Source.SELF;
        if (teammate) return Source.TEAM;
        return hostile ? Source.HOSTILE : Source.UNKNOWN;
    }

    private static Kind type(ProjectileEntity e) {
        if (e instanceof EnderPearlEntity) return Kind.PEARL;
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

    private static boolean previewPearl(PlayerEntity player) {
        return PearlTracker.current() == null && player.isHolding(Items.ENDER_PEARL);
    }

    static Observation observe(MinecraftClient mc, int fullPaths) {
        if (mc.player == null || mc.world == null || !mc.player.isAlive() || mc.player.isSpectator()
                || mc.isPaused() || mc.currentScreen != null) return Observation.EMPTY;
        var cfg = OneSwapConfig.get();
        boolean hud = CombatScene.active(mc);
        var options = options(cfg, hud);
        var observed = hud && cfg.incomingAim ? IncomingAim.collect(mc) : List.<IncomingAim.Draw>of();
        if (!options.active() && observed.isEmpty()) return Observation.EMPTY;
        Set<IncomingAim.Release> released = observed.isEmpty() ? Set.of() : new HashSet<>();
        var player = mc.player;
        Vec3d eye = player.getEyePos();
        var launches = new ArrayList<Launch>();
        if (options.pearls && previewPearl(player)) {
            var pearl = PlayerPath.of(mc).shot(0).launch(player.getRotationVector());
            launches.add(new Launch(HELD_PEARL, player.getUuid(), Kind.PEARL, Source.SELF, pearl.position(),
                    pearl.velocity(), 0, owners(player), false, EntityType.ENDER_PEARL.getDimensions().getBoxAt(pearl.position())));
        }
        for (var entity : mc.world.getEntities()) {
            if (!(entity instanceof ProjectileEntity e) || e.isRemoved()) continue;
            if (!observed.isEmpty() && e.age <= 2 && e instanceof PersistentProjectileEntity
                    && e.getOwner() instanceof PlayerEntity archer) {
                released.add(new IncomingAim.Release(archer.getUuid(), e instanceof TridentEntity ? Kind.TRIDENT : Kind.ARROW));
            }
            if (!options.active() || e.isTouchingWater() || e.isInLava() || e.getVelocity().lengthSquared() < 1e-8
                    || e.squaredDistanceTo(player) > TargetScan.RANGE * TargetScan.RANGE) continue;
            Kind kind = type(e);
            if (kind == null) continue;
            Entity owner = e.getOwner();
            if (kind != Kind.PEARL && owner != player
                    && !approaching(e.getEntityPos().subtract(eye), e.getVelocity(), player.getVelocity())) continue;
            Source source = source(owner == player, owner != null && player.isTeammate(owner),
                    owner != null && (ThreatTracker.isThreat(owner, player, cfg.hostilePlayerTracking)
                            || owner instanceof PlayerEntity other && EnemyMarks.preferred(other)
                            || DamageLedger.INSTANCE.attackedBy(owner.getUuid())));
            if (!options.tracks(kind, source)) continue;
            if ((source != Source.SELF || kind != Kind.PEARL)
                    && (e.isInvisibleTo(player) || !Targeting.open(mc, eye, e.getEntityPos()))) continue;
            launches.add(new Launch(e.getId(), e.getUuid(), kind, source, e.getEntityPos(), e.getVelocity(), e.age,
                    owners(owner), ((ProjectileAccessor) e).oneswap$leftOwner(), e.getBoundingBox()));
        }
        var draws = IncomingAim.select(mc, observed, released, Math.min(8, fullPaths));
        if (launches.isEmpty() && draws.isEmpty()) return Observation.EMPTY;
        var scene = ProjectilePath.bodies(mc, Set.of(), e -> true);
        var terrain = terrain(mc);
        var path = PlayerPath.of(mc);
        var results = new ArrayList<Prediction>();
        if (launches.size() > fullPaths) {
            launches.sort(Comparator.comparingDouble(a -> a.origin.squaredDistanceTo(eye)));
        }
        var shortPaths = new Options(false, false, false, true, options.guard);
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
            if (result != null) results.add(result);
        }
        results.sort(Comparator.comparing((Prediction p) -> !p.danger()).thenComparingDouble(Prediction::time)
                .thenComparing(Prediction::uuid));
        if (draws.isEmpty()) return new Observation(List.copyOf(results), Map.of());
        var aims = new HashMap<UUID, IncomingAim>();
        var previewOnly = new Options(false, false, true, false, false);
        for (var draw : draws) {
            var launch = draw.launch();
            var bodies = obstacles(mc, scene, launch, draw.shooter());
            var result = solve(launch, bodies, player.getUuid(), path, terrain, previewOnly);
            var aim = IncomingAim.from(draw.held(), draw.direction(), result);
            if (aim != null) aims.put(aim.uuid(), aim);
        }
        return new Observation(List.copyOf(results), Map.copyOf(aims));
    }

    private static List<ProjectilePath.Body> obstacles(MinecraftClient mc, List<ProjectilePath.Body> scene,
                                                        Launch launch, Entity owner) {
        var bodies = new ArrayList<ProjectilePath.Body>();
        for (var body : scene) {
            var e = mc.world.getEntity(body.id());
            if (e == null || e instanceof ProjectileEntity && body.id().equals(launch.uuid)) continue;
            if (launch.kind.blastRadius() > 0 && (e.noClip || e instanceof AbstractWindChargeEntity
                    || e.getType() == EntityType.END_CRYSTAL)) continue;
            if (launch.kind.persistent() && owner instanceof PlayerEntity archer
                    && e instanceof PlayerEntity other && !archer.shouldDamagePlayer(other)) continue;
            bodies.add(body);
        }
        return bodies;
    }

    private static Terrain terrain(MinecraftClient mc) {
        var player = mc.player;
        return new Terrain() {
            public ProjectilePath.Hit block(Vec3d from, Vec3d to, int tick) {
                return ProjectilePath.obstruction(mc, from, to, tick);
            }

            public boolean clear(Vec3d from, Vec3d to) {
                return Targeting.open(mc, from, to);
            }

            public Box standing(Launch launch, Vec3d from) {
                var owner = launch.id == HELD_PEARL ? player : mc.world.getEntityById(launch.id) instanceof EnderPearlEntity e
                        ? e.getOwner() : null;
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
        if (launch.kind == Kind.PEARL || launch.source == Source.SELF) return Risk.NONE;
        if (player.equals(hit.entity())) return Risk.DIRECT;
        double radius = launch.kind.blastRadius();
        if (radius == 0) return Risk.NONE;
        var center = hit.side() == null ? hit.position()
                : hit.position().add(Vec3d.of(hit.side().getVector()).multiply(0.25));
        var self = path.at(tick);
        var offset = path.at(tick + 1).feet().subtract(self.feet()).multiply(hit.time() - tick);
        return self.feet().add(offset).squaredDistanceTo(center) < radius * radius
                && terrain.clear(self.eye().add(offset), center) ? Risk.BLAST : Risk.NONE;
    }

    static Prediction solve(Launch launch, List<ProjectilePath.Body> bodies, UUID player, PlayerPath path,
                            Terrain terrain, Options options) {
        boolean pearl = launch.kind == Kind.PEARL;
        boolean whole = options.full(launch.kind, launch.source);
        Vec3d from = launch.origin;
        Vec3d v = launch.velocity;
        boolean visible = whole;
        List<Vec3d> nodes = whole || options.warnings ? new ArrayList<>(whole ? 16 : 4) : List.of();
        if (whole) nodes.add(from);
        Vec3d[] tail = !whole && options.warnings ? new Vec3d[4] : null;
        boolean left = launch.leftOwner;
        int limit = pearl || launch.source == Source.SELF ? ArrowBallistics.MAX_TICKS
                : !whole && !options.warnings ? 10 : 36;
        for (int t = 0; t < limit; t++) {
            if (pearl) v = new PearlBallistics.Pearl(from, v, launch.age + t).next().velocity();
            Vec3d to = from.add(v);
            var block = terrain.block(from, to, t);
            // 箭与三叉戟在检测首碰前更新所有者豁免，珍珠与风弹在完成移动之后更新。
            if (!left && launch.kind.persistent()) left = departed(launch, bodies, player, path, from, v, t);
            double margin = ArrowBallistics.margin(launch.age + t + 1);
            var first = ProjectilePath.first(block, bodies, from, to, t, 1, margin, left ? Set.of() : launch.owners);
            if (left || !launch.owners.contains(player)) {
                var self = path.at(t);
                var next = path.at(t + 1);
                if (!next.reliable() && !pearl && launch.source != Source.SELF) break;
                if (next.reliable()) first = ProjectilePath.nearer(first, from, to, t, player,
                        self.body().expand(margin), next.feet().subtract(self.feet()));
            }
            if (first != null && first.type() == ProjectilePath.Type.UNKNOWN) break;
            Vec3d end = first == null ? to : first.position();
            if (visible && terrain.clear(path.at(0).eye(), end.lerp(from, 0.01))) nodes.add(end);
            else visible = false;
            if (tail != null) tail[t % 4] = from;
            if (first != null) {
                Risk risk = risk(launch, first, player, path, terrain, t);
                if (!whole && risk == Risk.NONE) return null;
                if (tail != null) {
                    for (int i = Math.max(0, t - 2); i <= t; i++) {
                        Vec3d node = tail[i % 4];
                        if (terrain.clear(path.at(0).eye(), node)) nodes.add(node);
                        else nodes.clear();
                    }
                    if (terrain.clear(path.at(0).eye(), end.lerp(from, 0.01))) nodes.add(end);
                }
                // 原版珍珠传送读取 getLastRenderPos()，对应首碰线段的起点。
                var arrival = pearl && visible && first.side() == Direction.UP ? terrain.standing(launch, from) : null;
                return new Prediction(launch.id, launch.uuid, launch.kind, launch.source, launch.origin, v.normalize().negate(),
                        end, first.side(), arrival, first.time(), v.length(), risk, List.copyOf(nodes));
            }
            if (!left && !launch.kind.persistent()) left = departed(launch, bodies, player, path, to, v, t + 1);
            from = to;
            if (launch.kind.persistent()) v = ArrowBallistics.nextVelocity(v);
        }
        if (!whole) return null;
        return new Prediction(launch.id, launch.uuid, launch.kind, launch.source, launch.origin, v.normalize().negate(),
                null, null, null, nodes.size() - 1, v.length(), Risk.NONE, List.copyOf(nodes));
    }
}
